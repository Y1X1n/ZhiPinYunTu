package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.Offer;
import com.zhipinyuntu.application.dto.OfferCreateRequest;
import com.zhipinyuntu.application.dto.OfferHrListItem;
import com.zhipinyuntu.application.dto.OfferHrView;
import com.zhipinyuntu.application.dto.OfferSeekerView;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.OfferRepository;
import com.zhipinyuntu.application.repository.OfferRepository.OfferHrListRow;
import com.zhipinyuntu.application.repository.OfferRepository.OfferSeekerRow;
import com.zhipinyuntu.application.repository.TimelineRepository;
import com.zhipinyuntu.application.support.DirectTransactionManager;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * OfferService 单测：D9 拦截（40046 / 40003）、validUntil 校验（10002）、发放 upsert + 投递 OFFER_SENT + timeline + 通知、
 * 接受 / 拒绝（SENT 守卫 40047 / 过期 40048 / 投递终态 + timeline + 通知）、详情归属（20003 / 40045）、懒过期。
 */
@ExtendWith(MockitoExtension.class)
class OfferServiceTest {

    private static final long HR_UID = 7L;
    private static final long SEEKER_UID = 11L;
    private static final long OTHER_UID = 99L;
    private static final long COMPANY_ID = 5L;
    private static final long JOB_ID = 100L;
    private static final long APP_ID = 1001L;
    private static final long OFFER_ID = 600L;
    private static final String HR_AUTH = "Bearer hr-token";

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Mock
    private ApplicationRepository applicationRepository;
    @Mock
    private TimelineRepository timelineRepository;
    @Mock
    private OfferRepository offerRepository;
    @Mock
    private CompanyClient companyClient;
    @Mock
    private EventPublisher eventPublisher;
    @Mock
    private LazyExpiryService lazyExpiryService;

    private OfferService service;

    @BeforeEach
    void setUp() {
        service = new OfferService(applicationRepository, timelineRepository, offerRepository, companyClient,
                eventPublisher, lazyExpiryService, DirectTransactionManager.create());
    }

    private Application application(String status) {
        try {
            OffsetDateTime now = OffsetDateTime.now();
            return new Application(APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, "r-1",
                    objectMapper.readTree("{\"basic\":{\"name\":\"张三\"}}"), "Java后端", "某某科技", status,
                    "APPLY", 88, null, null, "DONE", 0, now, now);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Offer offer(String status, OffsetDateTime validUntil) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Offer(OFFER_ID, APP_ID, COMPANY_ID, SEEKER_UID, HR_UID, "Java后端", "Java后端工程师",
                "25K×14薪", LocalDate.of(2027, 1, 5), "上海", validUntil, "欢迎加入", status, now,
                "SENT".equals(status) ? null : now, now, now);
    }

    private OfferCreateRequest request(OffsetDateTime validUntil) {
        return new OfferCreateRequest("Java后端工程师", "25K×14薪", LocalDate.of(2027, 1, 5), "上海", validUntil,
                "欢迎加入");
    }

    private OfferCreateRequest validRequest() {
        return request(OffsetDateTime.now().plusDays(3));
    }

    // ------------------------------------------------------------------
    // create（D9）
    // ------------------------------------------------------------------

    @Test
    void create_interviewDone_upsertsOfferMovesApplicationAndNotifiesSeeker() {
        Application app = application("INTERVIEW_DONE");
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(offerRepository.upsert(eq(APP_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(HR_UID), eq("Java后端"),
                eq("Java后端工程师"), eq("25K×14薪"), eq(LocalDate.of(2027, 1, 5)), eq("上海"),
                any(OffsetDateTime.class), eq("欢迎加入"))).thenReturn(OFFER_ID);
        when(applicationRepository.updateStatus(APP_ID, "INTERVIEW_DONE", "OFFER_SENT")).thenReturn(1);
        Offer sent = offer("SENT", OffsetDateTime.now().plusDays(3));
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(sent));

        OfferSeekerView view = service.create(HR_UID, HR_AUTH, APP_ID, validRequest());

        assertThat(view.id()).isEqualTo(OFFER_ID);
        assertThat(view.applicationId()).isEqualTo(APP_ID);
        assertThat(view.status()).isEqualTo("SENT");
        assertThat(view.position()).isEqualTo("Java后端工程师");
        assertThat(view.salaryDetail()).isEqualTo("25K×14薪");
        assertThat(view.onboardDate()).isEqualTo(LocalDate.of(2027, 1, 5));
        assertThat(view.workLocation()).isEqualTo("上海");
        assertThat(view.jobTitle()).isEqualTo("Java后端");
        assertThat(view.companyName()).isEqualTo("某某科技");
        assertThat(view.remark()).isEqualTo("欢迎加入");
        assertThat(view.sentAt()).isNotNull();
        assertThat(view.respondedAt()).isNull();
        verify(applicationRepository).updateStatus(APP_ID, "INTERVIEW_DONE", "OFFER_SENT");
        verify(timelineRepository).insert(APP_ID, "INTERVIEW_DONE", "OFFER_SENT", "HR", HR_UID, "HR 发放 Offer");
        verify(eventPublisher).notifyUser(eq(SEEKER_UID), eq("OFFER_SENT"), eq("收到 Offer"),
                org.mockito.ArgumentMatchers.contains("《Java后端》已向您发放 Offer，请在"));
    }

    @Test
    void create_offerExpiredApplication_reissueReplacesOfferAndResetsStatus() {
        Application app = application("OFFER_EXPIRED");
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(offerRepository.upsert(eq(APP_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(HR_UID), eq("Java后端"),
                eq("Java后端工程师"), eq("25K×14薪"), eq(LocalDate.of(2027, 1, 5)), eq("上海"),
                any(OffsetDateTime.class), eq("欢迎加入"))).thenReturn(OFFER_ID);
        when(applicationRepository.updateStatus(APP_ID, "OFFER_EXPIRED", "OFFER_SENT")).thenReturn(1);
        when(offerRepository.findById(OFFER_ID))
                .thenReturn(Optional.of(offer("SENT", OffsetDateTime.now().plusDays(3))));

        OfferSeekerView view = service.create(HR_UID, HR_AUTH, APP_ID, validRequest());

        assertThat(view.status()).isEqualTo("SENT");
        verify(timelineRepository).insert(APP_ID, "OFFER_EXPIRED", "OFFER_SENT", "HR", HR_UID, "HR 发放 Offer");
    }

    @Test
    void create_offerSentButExpired_lazyExpiresThenReissues() {
        Application staleApp = application("OFFER_SENT");
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(staleApp));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        Offer expiredOffer = offer("SENT", OffsetDateTime.now().minusMinutes(1));
        when(offerRepository.findByApplicationId(APP_ID)).thenReturn(Optional.of(expiredOffer));
        when(lazyExpiryService.expireOfferIfDue(expiredOffer)).thenReturn(true);
        Application refreshed = application("OFFER_EXPIRED");
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(refreshed));
        when(offerRepository.upsert(eq(APP_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(HR_UID), eq("Java后端"),
                eq("Java后端工程师"), eq("25K×14薪"), eq(LocalDate.of(2027, 1, 5)), eq("上海"),
                any(OffsetDateTime.class), eq("欢迎加入"))).thenReturn(OFFER_ID);
        when(applicationRepository.updateStatus(APP_ID, "OFFER_EXPIRED", "OFFER_SENT")).thenReturn(1);
        when(offerRepository.findById(OFFER_ID))
                .thenReturn(Optional.of(offer("SENT", OffsetDateTime.now().plusDays(3))));

        service.create(HR_UID, HR_AUTH, APP_ID, validRequest());

        verify(lazyExpiryService).expireOfferIfDue(expiredOffer);
        verify(timelineRepository).insert(APP_ID, "OFFER_EXPIRED", "OFFER_SENT", "HR", HR_UID, "HR 发放 Offer");
    }

    @Test
    void create_offerSentOrAccepted_throws40003() {
        for (String status : List.of("OFFER_SENT", "ACCEPTED")) {
            Application app = application(status);
            when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
            when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
            if ("OFFER_SENT".equals(status)) {
                when(offerRepository.findByApplicationId(APP_ID))
                        .thenReturn(Optional.of(offer("SENT", OffsetDateTime.now().plusDays(1))));
                when(lazyExpiryService.expireOfferIfDue(any(Offer.class))).thenReturn(false);
            }
            when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));

            assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID, validRequest()))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));
        }
        verify(offerRepository, never()).upsert(anyLong(), anyLong(), anyLong(), anyLong(), any(), any(), any(),
                any(), any(), any(), any());
    }

    @Test
    void create_notInterviewDone_throws40046() {
        for (String status : List.of("TO_REVIEW", "CHATTING", "INVITED", "INTERVIEWING", "REJECTED")) {
            Application app = application(status);
            when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
            when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
            when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));

            assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID, validRequest()))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40046));
        }
        verify(offerRepository, never()).upsert(anyLong(), anyLong(), anyLong(), anyLong(), any(), any(), any(),
                any(), any(), any(), any());
        verifyNoInteractions(timelineRepository, eventPublisher);
    }

    @Test
    void create_validUntilNotInFuture_throws10002() {
        Application app = application("INTERVIEW_DONE");
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);

        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID,
                request(OffsetDateTime.now().minusMinutes(1))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(applicationRepository, never()).findByIdForUpdate(anyLong());
        verifyNoInteractions(offerRepository, timelineRepository);
    }

    @Test
    void create_missingRequiredFields_throws10001() {
        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID,
                new OfferCreateRequest(" ", "25K", null, null, OffsetDateTime.now().plusDays(1), null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID,
                new OfferCreateRequest("岗位", "25K", null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        verifyNoInteractions(applicationRepository, companyClient);
    }

    @Test
    void create_otherCompany_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEW_DONE")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID, validRequest()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(offerRepository, timelineRepository);
    }

    // ------------------------------------------------------------------
    // accept / decline
    // ------------------------------------------------------------------

    @Test
    void accept_sent_acceptsOfferAndClosesApplication() {
        Offer sent = offer("SENT", OffsetDateTime.now().plusDays(2));
        Offer accepted = offer("ACCEPTED", sent.validUntil());
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(sent), Optional.of(accepted));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(sent));
        when(offerRepository.updateResponded(OFFER_ID, "SENT", "ACCEPTED")).thenReturn(1);
        Application app = application("OFFER_SENT");
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "OFFER_SENT", "ACCEPTED")).thenReturn(1);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("ACCEPTED")));

        OfferSeekerView view = service.accept(SEEKER_UID, OFFER_ID);

        assertThat(view.status()).isEqualTo("ACCEPTED");
        assertThat(view.respondedAt()).isNotNull();
        verify(offerRepository).updateResponded(OFFER_ID, "SENT", "ACCEPTED");
        verify(applicationRepository).updateStatus(APP_ID, "OFFER_SENT", "ACCEPTED");
        verify(timelineRepository).insert(APP_ID, "OFFER_SENT", "ACCEPTED", "USER", SEEKER_UID,
                "候选人接受 Offer，入职结案");
        verify(eventPublisher).notifyUser(HR_UID, "OFFER_ACCEPTED", "候选人已接受 Offer",
                "《Java后端》候选人已接受 Offer，入职结案");
    }

    @Test
    void accept_notSent_throws40047() {
        Offer accepted = offer("ACCEPTED", OffsetDateTime.now().plusDays(2));
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(accepted));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(accepted));

        assertThatThrownBy(() -> service.accept(SEEKER_UID, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40047));
        verify(offerRepository, never()).updateResponded(anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void accept_expired_throws40048AndLazyExpires() {
        Offer expired = offer("SENT", OffsetDateTime.now().minusMinutes(1));
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(expired));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(expired));
        when(lazyExpiryService.expireOfferIfDue(expired)).thenReturn(true);

        assertThatThrownBy(() -> service.accept(SEEKER_UID, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40048));
        verify(lazyExpiryService).expireOfferIfDue(expired);
        verify(offerRepository, never()).updateResponded(anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void accept_otherSeeker_throws20003() {
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(offer("SENT", OffsetDateTime.now().plusDays(1))));

        assertThatThrownBy(() -> service.accept(OTHER_UID, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(offerRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void accept_missing_throws40045() {
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.accept(SEEKER_UID, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40045));
    }

    @Test
    void decline_sent_declinesOfferAndNotifiesHr() {
        Offer sent = offer("SENT", OffsetDateTime.now().plusDays(2));
        Offer declined = offer("DECLINED", sent.validUntil());
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(sent), Optional.of(declined));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(sent));
        when(offerRepository.updateResponded(OFFER_ID, "SENT", "DECLINED")).thenReturn(1);
        Application app = application("OFFER_SENT");
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "OFFER_SENT", "DECLINED")).thenReturn(1);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("DECLINED")));

        OfferSeekerView view = service.decline(SEEKER_UID, OFFER_ID);

        assertThat(view.status()).isEqualTo("DECLINED");
        verify(timelineRepository).insert(APP_ID, "OFFER_SENT", "DECLINED", "USER", SEEKER_UID, "候选人拒绝 Offer");
        verify(eventPublisher).notifyUser(HR_UID, "OFFER_DECLINED", "候选人拒绝了 Offer",
                "《Java后端》候选人拒绝了 Offer");
    }

    @Test
    void decline_notSent_throws40047() {
        Offer declined = offer("DECLINED", OffsetDateTime.now().plusDays(2));
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(declined));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(declined));

        assertThatThrownBy(() -> service.decline(SEEKER_UID, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40047));
        verify(offerRepository, never()).updateResponded(anyLong(), anyString(), anyString());
    }

    @Test
    void decline_expired_throws40048() {
        Offer expired = offer("SENT", OffsetDateTime.now().minusMinutes(1));
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(expired));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(expired));
        when(lazyExpiryService.expireOfferIfDue(expired)).thenReturn(true);

        assertThatThrownBy(() -> service.decline(SEEKER_UID, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40048));
        verify(lazyExpiryService).expireOfferIfDue(expired);
        verify(offerRepository, never()).updateResponded(anyLong(), anyString(), anyString());
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    @Test
    void detail_seekerOwner_returnsSeekerViewWithLazyExpiry() {
        Offer sent = offer("SENT", OffsetDateTime.now().plusDays(1));
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(sent));
        when(lazyExpiryService.expireOfferIfDue(sent)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("OFFER_SENT")));

        Object view = service.detail(SEEKER_UID, "SEEKER", null, OFFER_ID);

        assertThat(view).isInstanceOf(OfferSeekerView.class);
        OfferSeekerView seeker = (OfferSeekerView) view;
        assertThat(seeker.status()).isEqualTo("SENT");
        assertThat(seeker.companyName()).isEqualTo("某某科技");
        assertThat(seeker.validUntil()).isNotNull();
        verifyNoInteractions(companyClient);
    }

    @Test
    void detail_hrSameCompany_returnsHrViewWithSeekerName() {
        Offer sent = offer("SENT", OffsetDateTime.now().plusDays(1));
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(sent));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(lazyExpiryService.expireOfferIfDue(sent)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("OFFER_SENT")));

        Object view = service.detail(HR_UID, "HR", HR_AUTH, OFFER_ID);

        assertThat(view).isInstanceOf(OfferHrView.class);
        OfferHrView hr = (OfferHrView) view;
        assertThat(hr.seekerName()).isEqualTo("张三");
        assertThat(hr.companyName()).isEqualTo("某某科技");
        assertThat(hr.position()).isEqualTo("Java后端工程师");
    }

    @Test
    void detail_seekerOtherOrAdmin_throws20003() {
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(offer("SENT", OffsetDateTime.now().plusDays(1))));

        assertThatThrownBy(() -> service.detail(OTHER_UID, "SEEKER", null, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> service.detail(1L, "ADMIN", "Bearer admin", OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(lazyExpiryService);
    }

    @Test
    void detail_hrOtherCompany_throws20003() {
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.of(offer("SENT", OffsetDateTime.now().plusDays(1))));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.detail(HR_UID, "HR", HR_AUTH, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(lazyExpiryService);
    }

    @Test
    void detail_missing_throws40045() {
        when(offerRepository.findById(OFFER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail(SEEKER_UID, "SEEKER", null, OFFER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40045));
    }

    @Test
    void listMine_lazyExpiresAndMapsItems() {
        OffsetDateTime now = OffsetDateTime.now();
        OfferSeekerRow row = new OfferSeekerRow(OFFER_ID, APP_ID, "Java后端", "某某科技", "Java后端工程师",
                "25K×14薪", LocalDate.of(2027, 1, 5), "上海", now.plusDays(3), "欢迎加入", "SENT", now, null);
        when(offerRepository.countBySeeker(SEEKER_UID)).thenReturn(1L);
        when(offerRepository.findBySeeker(SEEKER_UID, 10, 0L)).thenReturn(List.of(row));

        PageResult<OfferSeekerView> page = service.listMine(SEEKER_UID, 1, 10);

        verify(lazyExpiryService).expireDueOffersForSeeker(SEEKER_UID);
        assertThat(page.total()).isEqualTo(1);
        OfferSeekerView item = page.items().get(0);
        assertThat(item.companyName()).isEqualTo("某某科技");
        assertThat(item.position()).isEqualTo("Java后端工程师");
        assertThat(item.status()).isEqualTo("SENT");
    }

    @Test
    void listForHr_lazyExpiresAndMapsItems() {
        OffsetDateTime now = OffsetDateTime.now();
        OfferHrListRow row = new OfferHrListRow(OFFER_ID, APP_ID, JOB_ID, "Java后端", "张三", "Java后端工程师",
                "SENT", now.plusDays(3), now, null);
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(offerRepository.countByCompany(COMPANY_ID)).thenReturn(1L);
        when(offerRepository.findByCompany(COMPANY_ID, 10, 0L)).thenReturn(List.of(row));

        PageResult<OfferHrListItem> page = service.listForHr(HR_UID, HR_AUTH, 1, 10);

        verify(lazyExpiryService).expireDueOffersForCompany(COMPANY_ID);
        assertThat(page.total()).isEqualTo(1);
        OfferHrListItem item = page.items().get(0);
        assertThat(item.jobId()).isEqualTo(JOB_ID);
        assertThat(item.seekerName()).isEqualTo("张三");
        assertThat(item.status()).isEqualTo("SENT");
    }

    @Test
    void listForHr_hrWithoutCompany_returnsEmptyPage() {
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(null);

        PageResult<OfferHrListItem> page = service.listForHr(HR_UID, HR_AUTH, 1, 10);

        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
        verifyNoInteractions(offerRepository, lazyExpiryService);
    }
}
