package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.client.JobClient;
import com.zhipinyuntu.application.client.JobSnapshot;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.InterviewSession;
import com.zhipinyuntu.application.domain.InterviewSessionItem;
import com.zhipinyuntu.application.dto.InviteCreateRequest;
import com.zhipinyuntu.application.dto.InviteHrListItem;
import com.zhipinyuntu.application.dto.InviteHrView;
import com.zhipinyuntu.application.dto.InviteSeekerListItem;
import com.zhipinyuntu.application.dto.InviteSeekerView;
import com.zhipinyuntu.application.dto.QuestionsPutRequest;
import com.zhipinyuntu.application.dto.QuestionsPutResponse;
import com.zhipinyuntu.application.dto.ReportPostRequest;
import com.zhipinyuntu.application.dto.ReportPostResponse;
import com.zhipinyuntu.application.event.InterviewConfirmedPayload;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository.InviteHrListRow;
import com.zhipinyuntu.application.repository.InterviewInviteRepository.InviteSeekerListRow;
import com.zhipinyuntu.application.repository.InterviewSessionRepository;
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

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * InterviewInviteService 单测：发起邀约状态守卫与默认截止时间、confirm（PENDING 守卫 / 过期 40042 / Kafka 事件 /
 * 通知）、decline、withdraw（M6：PENDING/CONFIRMED 撤回 + 投递退回 CHATTING + timeline + 通知候选人；各非法状态 /
 * 已撤回 / 面试中 → 40041；非本企业 20003；不存在 40040）、内部回写 questions（仅 CONFIRMED 生效）/ report
 * （写 Mongo + timeline + 幂等）、详情视角隔离（SEEKER 不含 report，D8）。
 */
@ExtendWith(MockitoExtension.class)
class InterviewInviteServiceTest {

    private static final long HR_UID = 7L;
    private static final long SEEKER_UID = 11L;
    private static final long OTHER_UID = 99L;
    private static final long COMPANY_ID = 5L;
    private static final long JOB_ID = 100L;
    private static final long APP_ID = 1001L;
    private static final long INVITE_ID = 500L;
    private static final String HR_AUTH = "Bearer hr-token";

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Mock
    private ApplicationRepository applicationRepository;
    @Mock
    private TimelineRepository timelineRepository;
    @Mock
    private InterviewInviteRepository inviteRepository;
    @Mock
    private InterviewSessionRepository sessionRepository;
    @Mock
    private CompanyClient companyClient;
    @Mock
    private JobClient jobClient;
    @Mock
    private EventPublisher eventPublisher;
    @Mock
    private LazyExpiryService lazyExpiryService;

    private InterviewInviteService service;

    @BeforeEach
    void setUp() {
        service = new InterviewInviteService(applicationRepository, timelineRepository, inviteRepository,
                sessionRepository, companyClient, jobClient, eventPublisher, lazyExpiryService, objectMapper,
                DirectTransactionManager.create());
    }

    private Application application(String status) {
        try {
            OffsetDateTime now = OffsetDateTime.now();
            return new Application(APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, "r-1",
                    objectMapper.readTree("{\"basic\":{\"name\":\"张三\"},\"skills\":[\"Java\"]}"),
                    "Java后端", "某某科技", status, "APPLY", 88, null, null, "DONE", 0, now, now);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private InterviewInvite invite(String status, OffsetDateTime confirmDeadline, OffsetDateTime answerDeadline,
                                   boolean questionsReady, boolean reportReady) {
        OffsetDateTime now = OffsetDateTime.now();
        String questions = questionsReady
                ? "[{\"index\":0,\"text\":\"请介绍 JVM 内存模型\",\"dimension\":\"专业能力\"}]" : null;
        return new InterviewInvite(INVITE_ID, APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, HR_UID, status,
                "请按时参加", "Java基础与项目经验", confirmDeadline, answerDeadline, questions, questionsReady,
                reportReady, now, now);
    }

    private InterviewInvite pendingInvite() {
        return invite("PENDING", OffsetDateTime.now().plusDays(3), OffsetDateTime.now().plusDays(5), false, false);
    }

    private JobSnapshot jobSnapshot() {
        try {
            return new JobSnapshot(JOB_ID, HR_UID, COMPANY_ID, "某某科技", "Java后端", "负责后端开发",
                    objectMapper.readTree("{\"skills\":[\"Java\"],\"dimensions\":[],\"summary\":\"s\"}"),
                    "上海", "Java", "FULL_TIME", 20000, 35000, false, "3-5年", "本科", "PUBLISHED");
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ------------------------------------------------------------------
    // create
    // ------------------------------------------------------------------

    @Test
    void create_toReview_insertsInviteMovesApplicationAndNotifiesSeeker() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW")));
        ArgumentCaptor<OffsetDateTime> confirmCaptor = ArgumentCaptor.forClass(OffsetDateTime.class);
        ArgumentCaptor<OffsetDateTime> answerCaptor = ArgumentCaptor.forClass(OffsetDateTime.class);
        when(inviteRepository.insert(eq(APP_ID), eq(JOB_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(HR_UID),
                eq("请按时参加"), eq("Java基础与项目经验"), confirmCaptor.capture(), answerCaptor.capture()))
                .thenReturn(INVITE_ID);
        when(applicationRepository.updateStatus(APP_ID, "TO_REVIEW", "INVITED")).thenReturn(1);
        InterviewInvite created = pendingInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(created));

        InviteHrView view = service.create(HR_UID, HR_AUTH, APP_ID,
                new InviteCreateRequest("  请按时参加 ", "Java基础与项目经验", null, null));

        OffsetDateTime now = OffsetDateTime.now();
        assertThat(confirmCaptor.getValue()).isAfterOrEqualTo(now.plusHours(71)).isBeforeOrEqualTo(now.plusHours(73));
        assertThat(answerCaptor.getValue()).isAfterOrEqualTo(now.plusHours(119)).isBeforeOrEqualTo(now.plusHours(121));
        verify(applicationRepository).updateStatus(APP_ID, "TO_REVIEW", "INVITED");
        verify(timelineRepository).insert(APP_ID, "TO_REVIEW", "INVITED", "HR", HR_UID, "HR 发送面试邀约");
        verify(eventPublisher).notifyUser(eq(SEEKER_UID), eq("INTERVIEW_INVITE"), eq("收到面试邀约"),
                org.mockito.ArgumentMatchers.contains("《Java后端》邀请您参加 AI 面试，请在"));
        assertThat(view.id()).isEqualTo(INVITE_ID);
        assertThat(view.status()).isEqualTo("PENDING");
        assertThat(view.seekerName()).isEqualTo("张三");
        assertThat(view.jobTitle()).isEqualTo("Java后端");
        assertThat(view.sessionProgress()).isNull();
        assertThat(view.report()).isNull();
    }

    @Test
    void create_explicitAnswerDeadline_usesMaxOfNowPlus120hAndConfirmPlus24h() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("CHATTING")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("CHATTING")));
        OffsetDateTime confirm = OffsetDateTime.now().plusHours(100);
        ArgumentCaptor<OffsetDateTime> answerCaptor = ArgumentCaptor.forClass(OffsetDateTime.class);
        when(inviteRepository.insert(eq(APP_ID), eq(JOB_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(HR_UID),
                eq(null), eq(null), eq(confirm), answerCaptor.capture())).thenReturn(INVITE_ID);
        when(applicationRepository.updateStatus(APP_ID, "CHATTING", "INVITED")).thenReturn(1);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pendingInvite()));

        service.create(HR_UID, HR_AUTH, APP_ID, new InviteCreateRequest(null, null, confirm, null));

        assertThat(answerCaptor.getValue()).isEqualTo(confirm.plusHours(24));
    }

    @Test
    void create_invitedWithDeclinedLatest_isAllowed() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        InterviewInvite declined = invite("DECLINED", OffsetDateTime.now().plusDays(1),
                OffsetDateTime.now().plusDays(3), false, false);
        when(inviteRepository.findLatestByApplicationId(APP_ID)).thenReturn(Optional.of(declined));
        when(lazyExpiryService.expireInviteIfDue(declined)).thenReturn(false);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(inviteRepository.insert(eq(APP_ID), eq(JOB_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(HR_UID),
                eq(null), eq(null), any(OffsetDateTime.class), any(OffsetDateTime.class))).thenReturn(INVITE_ID);
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "INVITED")).thenReturn(1);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pendingInvite()));

        InviteHrView view = service.create(HR_UID, HR_AUTH, APP_ID, new InviteCreateRequest(null, null, null, null));

        assertThat(view.id()).isEqualTo(INVITE_ID);
        verify(timelineRepository).insert(APP_ID, "INVITED", "INVITED", "HR", HR_UID, "HR 发送面试邀约");
    }

    @Test
    void create_invitedWithPendingLatest_throws40003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        InterviewInvite pending = pendingInvite();
        when(inviteRepository.findLatestByApplicationId(APP_ID)).thenReturn(Optional.of(pending));
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(false);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INVITED")));

        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID,
                new InviteCreateRequest(null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));
        verify(inviteRepository, never()).insert(anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), any(), any(),
                any(), any());
    }

    @Test
    void create_offerSentApplication_throws40003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("OFFER_SENT")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("OFFER_SENT")));

        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID,
                new InviteCreateRequest(null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));
        verifyNoInteractions(timelineRepository, eventPublisher);
    }

    @Test
    void create_invalidDeadlines_throws10002() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);

        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID, new InviteCreateRequest(null, null,
                OffsetDateTime.now().minusMinutes(1), null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        OffsetDateTime confirm = OffsetDateTime.now().plusHours(10);
        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID, new InviteCreateRequest(null, null,
                confirm, confirm.minusHours(1))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(applicationRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void create_otherCompany_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.create(HR_UID, HR_AUTH, APP_ID, new InviteCreateRequest(null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(inviteRepository, timelineRepository);
    }

    // ------------------------------------------------------------------
    // confirm
    // ------------------------------------------------------------------

    @Test
    void confirm_pending_movesToConfirmedNotifiesHrAndPublishesKafkaEvent() throws Exception {
        InterviewInvite pending = pendingInvite();
        InterviewInvite confirmed = invite("CONFIRMED", pending.confirmDeadline(), pending.answerDeadline(),
                false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending), Optional.of(confirmed));
        when(lazyExpiryService.expireInviteForConfirm(pending)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(pending));
        when(inviteRepository.updateStatus(INVITE_ID, "PENDING", "CONFIRMED")).thenReturn(1);
        Application app = application("INVITED");
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(jobClient.getJob(JOB_ID)).thenReturn(jobSnapshot());

        InviteSeekerView view = service.confirm(SEEKER_UID, INVITE_ID);

        assertThat(view.status()).isEqualTo("CONFIRMED");
        assertThat(view.id()).isEqualTo(INVITE_ID);
        assertThat(view.jobTitle()).isEqualTo("Java后端");
        assertThat(view.companyName()).isEqualTo("某某科技");
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
        verify(eventPublisher).notifyUser(HR_UID, "INVITE_CONFIRMED", "候选人已确认面试邀约",
                "《Java后端》候选人已确认参加面试");
        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publish(eq("zpy.interview.confirmed"), eq("interview.confirmed"),
                payloadCaptor.capture());
        InterviewConfirmedPayload payload = (InterviewConfirmedPayload) payloadCaptor.getValue();
        assertThat(payload.inviteId()).isEqualTo(INVITE_ID);
        assertThat(payload.applicationId()).isEqualTo(APP_ID);
        assertThat(payload.job().title()).isEqualTo("Java后端");
        assertThat(payload.job().description()).isEqualTo("负责后端开发");
        assertThat(payload.job().city()).isEqualTo("上海");
        assertThat(payload.job().category()).isEqualTo("Java");
        assertThat(payload.job().experience()).isEqualTo("3-5年");
        assertThat(payload.job().education()).isEqualTo("本科");
        assertThat(payload.job().profile().path("skills").get(0).asText()).isEqualTo("Java");
        assertThat(payload.resume().path("basic").path("name").asText()).isEqualTo("张三");
        assertThat(payload.focus()).isEqualTo("Java基础与项目经验");
    }

    @Test
    void confirm_jobSnapshotUnavailable_stillPublishesWithTitleFallback() {
        InterviewInvite pending = pendingInvite();
        InterviewInvite confirmed = invite("CONFIRMED", pending.confirmDeadline(), pending.answerDeadline(),
                false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending), Optional.of(confirmed));
        when(lazyExpiryService.expireInviteForConfirm(pending)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(pending));
        when(inviteRepository.updateStatus(INVITE_ID, "PENDING", "CONFIRMED")).thenReturn(1);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(jobClient.getJob(JOB_ID)).thenThrow(new BizException(60003, "服务暂不可用"));

        service.confirm(SEEKER_UID, INVITE_ID);

        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publish(eq("zpy.interview.confirmed"), eq("interview.confirmed"),
                payloadCaptor.capture());
        InterviewConfirmedPayload payload = (InterviewConfirmedPayload) payloadCaptor.getValue();
        assertThat(payload.job().title()).isEqualTo("Java后端");
        assertThat(payload.job().description()).isNull();
    }

    @Test
    void confirm_nonPending_throws40041() {
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().plusDays(1),
                OffsetDateTime.now().plusDays(3), false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmed));
        when(lazyExpiryService.expireInviteForConfirm(confirmed)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(confirmed));

        assertThatThrownBy(() -> service.confirm(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40041));
        verify(inviteRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher, jobClient);
    }

    @Test
    void confirm_pastConfirmDeadline_throws40042WithoutEvent() {
        InterviewInvite pending = invite("PENDING", OffsetDateTime.now().minusMinutes(1),
                OffsetDateTime.now().plusDays(3), false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending));
        when(lazyExpiryService.expireInviteForConfirm(pending)).thenReturn(true);

        assertThatThrownBy(() -> service.confirm(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40042));
        verify(inviteRepository, never()).findByIdForUpdate(anyLong());
        verifyNoInteractions(eventPublisher, jobClient);
    }

    @Test
    void confirm_otherSeeker_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pendingInvite()));

        assertThatThrownBy(() -> service.confirm(OTHER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(lazyExpiryService, eventPublisher);
        verify(inviteRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void confirm_missingInvite_throws40040() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirm(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40040));
    }

    // ------------------------------------------------------------------
    // decline
    // ------------------------------------------------------------------

    @Test
    void decline_pending_setsDeclinedReturnsApplicationToChattingAndNotifiesHr() {
        InterviewInvite pending = pendingInvite();
        InterviewInvite declined = invite("DECLINED", pending.confirmDeadline(), pending.answerDeadline(), false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending), Optional.of(declined));
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(pending));
        when(inviteRepository.updateStatus(INVITE_ID, "PENDING", "DECLINED")).thenReturn(1);
        Application app = application("INVITED");
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "CHATTING")).thenReturn(1);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));

        InviteSeekerView view = service.decline(SEEKER_UID, INVITE_ID);

        assertThat(view.status()).isEqualTo("DECLINED");
        verify(timelineRepository).insert(APP_ID, "INVITED", "CHATTING", "USER", SEEKER_UID, "候选人拒绝面试邀约");
        verify(eventPublisher).notifyUser(HR_UID, "INVITE_DECLINED", "候选人拒绝了面试邀约",
                "《Java后端》候选人拒绝了面试邀约");
        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
    }

    @Test
    void decline_nonPending_throws40041() {
        InterviewInvite declined = invite("DECLINED", OffsetDateTime.now().plusDays(1),
                OffsetDateTime.now().plusDays(3), false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(declined));
        when(lazyExpiryService.expireInviteIfDue(declined)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(declined));

        assertThatThrownBy(() -> service.decline(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40041));
        verify(inviteRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void decline_expiredPending_throws40042() {
        InterviewInvite pending = pendingInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending));
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(true);

        assertThatThrownBy(() -> service.decline(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40042));
        verify(inviteRepository, never()).updateStatus(anyLong(), anyString(), anyString());
    }

    // ------------------------------------------------------------------
    // withdraw（M6_CONTRACTS §1）
    // ------------------------------------------------------------------

    @Test
    void withdraw_pending_setsWithdrawnReturnsApplicationToChattingAndNotifiesSeeker() {
        InterviewInvite pending = pendingInvite();
        InterviewInvite withdrawn = invite("WITHDRAWN", pending.confirmDeadline(), pending.answerDeadline(),
                false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending), Optional.of(withdrawn));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(pending));
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(inviteRepository.updateStatus(INVITE_ID, "PENDING", "WITHDRAWN")).thenReturn(1);
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "CHATTING")).thenReturn(1);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INVITED")));

        InviteHrView view = service.withdraw(HR_UID, HR_AUTH, INVITE_ID);

        assertThat(view.id()).isEqualTo(INVITE_ID);
        assertThat(view.status()).isEqualTo("WITHDRAWN");
        assertThat(view.jobTitle()).isEqualTo("Java后端");
        assertThat(view.seekerName()).isEqualTo("张三");
        assertThat(view.report()).isNull();
        verify(inviteRepository).updateStatus(INVITE_ID, "PENDING", "WITHDRAWN");
        verify(applicationRepository).updateStatus(APP_ID, "INVITED", "CHATTING");
        verify(timelineRepository).insert(APP_ID, "INVITED", "CHATTING", "HR", HR_UID, "HR 撤回面试邀约");
        verify(eventPublisher).notifyUser(SEEKER_UID, "INVITE_WITHDRAWN", "面试邀约已撤回",
                "《Java后端》的面试邀约已被企业撤回");
        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
    }

    @Test
    void withdraw_confirmed_setsWithdrawnReturnsApplicationToChattingAndNotifiesSeeker() {
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().plusDays(1),
                OffsetDateTime.now().plusDays(3), true, false);
        InterviewInvite withdrawn = invite("WITHDRAWN", confirmed.confirmDeadline(), confirmed.answerDeadline(),
                true, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmed), Optional.of(withdrawn));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(lazyExpiryService.expireInviteIfDue(confirmed)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(confirmed));
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(inviteRepository.updateStatus(INVITE_ID, "CONFIRMED", "WITHDRAWN")).thenReturn(1);
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "CHATTING")).thenReturn(1);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INVITED")));

        InviteHrView view = service.withdraw(HR_UID, HR_AUTH, INVITE_ID);

        assertThat(view.status()).isEqualTo("WITHDRAWN");
        verify(inviteRepository).updateStatus(INVITE_ID, "CONFIRMED", "WITHDRAWN");
        verify(applicationRepository).updateStatus(APP_ID, "INVITED", "CHATTING");
        verify(timelineRepository).insert(APP_ID, "INVITED", "CHATTING", "HR", HR_UID, "HR 撤回面试邀约");
        verify(eventPublisher).notifyUser(SEEKER_UID, "INVITE_WITHDRAWN", "面试邀约已撤回",
                "《Java后端》的面试邀约已被企业撤回");
    }

    @Test
    void withdraw_nonWithdrawableStatuses_throw40041() {
        for (String state : List.of("WITHDRAWN", "DECLINED", "EXPIRED", "COMPLETED")) {
            InterviewInvite invite = invite(state, OffsetDateTime.now().plusDays(1),
                    OffsetDateTime.now().plusDays(3), false, false);
            when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
            when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
            when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(invite));

            assertThatThrownBy(() -> service.withdraw(HR_UID, HR_AUTH, INVITE_ID))
                    .as("status=%s", state)
                    .isInstanceOfSatisfying(BizException.class,
                            ex -> assertThat(ex.getCode()).isEqualTo(40041));
        }
        verify(inviteRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verify(applicationRepository, never()).findByIdForUpdate(anyLong());
        verifyNoInteractions(timelineRepository, eventPublisher);
    }

    @Test
    void withdraw_interviewingApplication_throws40041() {
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().plusDays(1),
                OffsetDateTime.now().plusDays(3), true, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmed));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(lazyExpiryService.expireInviteIfDue(confirmed)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(confirmed));
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("INTERVIEWING")));

        assertThatThrownBy(() -> service.withdraw(HR_UID, HR_AUTH, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40041));
        verify(inviteRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verifyNoInteractions(timelineRepository, eventPublisher);
    }

    @Test
    void withdraw_pendingPastConfirmDeadline_lazyExpiresThen40041() {
        InterviewInvite pending = invite("PENDING", OffsetDateTime.now().minusMinutes(1),
                OffsetDateTime.now().plusDays(3), false, false);
        InterviewInvite expired = invite("EXPIRED", pending.confirmDeadline(), pending.answerDeadline(),
                false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(true);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> service.withdraw(HR_UID, HR_AUTH, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40041));
        verify(inviteRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verifyNoInteractions(timelineRepository, eventPublisher);
    }

    @Test
    void withdraw_otherCompany_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pendingInvite()));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.withdraw(HR_UID, HR_AUTH, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(lazyExpiryService, timelineRepository, eventPublisher);
        verify(inviteRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void withdraw_hrWithoutCompany_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pendingInvite()));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(null);

        assertThatThrownBy(() -> service.withdraw(HR_UID, HR_AUTH, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(lazyExpiryService, timelineRepository, eventPublisher);
    }

    @Test
    void withdraw_missingInvite_throws40040() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.withdraw(HR_UID, HR_AUTH, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40040));
        verifyNoInteractions(companyClient, lazyExpiryService, timelineRepository, eventPublisher);
    }

    // ------------------------------------------------------------------
    // 内部：questions / report
    // ------------------------------------------------------------------

    private QuestionsPutRequest questionsRequest() throws Exception {
        return new QuestionsPutRequest(objectMapper.readTree(
                "[{\"index\":0,\"text\":\"请介绍 JVM 内存模型\",\"dimension\":\"专业能力\",\"difficulty\":\"MEDIUM\"}]"));
    }

    @Test
    void putQuestions_confirmed_writesJsonAndReturnsReady() throws Exception {
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().plusDays(1),
                OffsetDateTime.now().plusDays(3), false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmed));
        when(lazyExpiryService.expireInviteIfDue(confirmed)).thenReturn(false);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        when(inviteRepository.updateQuestions(eq(INVITE_ID), jsonCaptor.capture(), eq("CONFIRMED"))).thenReturn(1);

        QuestionsPutResponse resp = service.putQuestions(INVITE_ID, questionsRequest());

        assertThat(resp.id()).isEqualTo(INVITE_ID);
        assertThat(resp.questionsReady()).isTrue();
        assertThat(jsonCaptor.getValue()).contains("请介绍 JVM 内存模型").contains("专业能力");
    }

    @Test
    void putQuestions_expiredConfirmed_doesNotWrite() throws Exception {
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusMinutes(1), false, false);
        InterviewInvite expired = invite("EXPIRED", confirmed.confirmDeadline(), confirmed.answerDeadline(),
                false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmed), Optional.of(expired));
        when(lazyExpiryService.expireInviteIfDue(confirmed)).thenReturn(true);

        QuestionsPutResponse resp = service.putQuestions(INVITE_ID, questionsRequest());

        assertThat(resp.questionsReady()).isFalse();
        verify(inviteRepository, never()).updateQuestions(anyLong(), anyString(), anyString());
    }

    @Test
    void putQuestions_notConfirmed_isNoOpSuccess() throws Exception {
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1), false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(completed));

        QuestionsPutResponse resp = service.putQuestions(INVITE_ID, questionsRequest());

        assertThat(resp.id()).isEqualTo(INVITE_ID);
        verify(inviteRepository, never()).updateQuestions(anyLong(), anyString(), anyString());
        verifyNoInteractions(lazyExpiryService);
    }

    @Test
    void putQuestions_invalidBody_throws10002() {
        assertThatThrownBy(() -> service.putQuestions(INVITE_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.putQuestions(INVITE_ID,
                new QuestionsPutRequest(objectMapper.createObjectNode())))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(inviteRepository);
    }

    private ReportPostRequest reportRequest() throws Exception {
        return new ReportPostRequest(
                objectMapper.readTree("""
                        {"overallScore":82,"dimensionScores":[{"dimension":"专业能力","score":85}],
                         "strengths":["基础扎实"],"risks":["追问深度一般"],"suggestion":"HIRE","summary":"整体良好"}
                        """),
                objectMapper.readTree("""
                        [{"index":0,"dimension":"专业能力","score":85,"comment":"回答清晰","coveredPoints":["JVM"]}]
                        """));
    }

    @Test
    void postReport_firstTime_savesMongoMarksReadyAppendsTimelineAndNotifiesBothSides() throws Exception {
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1), true, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(completed));
        InterviewSession existing = new InterviewSession();
        existing.setId(String.valueOf(INVITE_ID));
        existing.setInviteId(INVITE_ID);
        existing.setApplicationId(APP_ID);
        existing.setStatus("COMPLETED");
        existing.setItems(new ArrayList<>());
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(existing));
        when(sessionRepository.save(any(InterviewSession.class))).thenReturn(existing);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(completed));
        when(inviteRepository.markReportReady(INVITE_ID)).thenReturn(1);
        Application app = application("INTERVIEW_DONE");
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));

        ReportPostResponse resp = service.postReport(INVITE_ID, reportRequest());

        assertThat(resp.id()).isEqualTo(INVITE_ID);
        assertThat(resp.reportReady()).isTrue();
        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(sessionRepository).save(sessionCaptor.capture());
        InterviewSession saved = sessionCaptor.getValue();
        assertThat(saved.getReport()).containsEntry("overallScore", 82);
        assertThat(saved.getItemScores()).hasSize(1);
        assertThat(saved.getItemScores().get(0)).containsEntry("coveredPoints", List.of("JVM"));
        verify(inviteRepository).markReportReady(INVITE_ID);
        verify(timelineRepository).insert(APP_ID, "INTERVIEW_DONE", "INTERVIEW_DONE", "SYSTEM", null,
                "面试评估报告已生成");
        verify(eventPublisher).notifyUser(HR_UID, "INTERVIEW_REPORT", "AI 面试评估报告已生成",
                "《Java后端》候选人面试报告已生成，请查看");
        verify(eventPublisher).notifyUser(SEEKER_UID, "INTERVIEW_DONE", "面试已完成",
                "您已完成《Java后端》AI 面试，请等待企业评估");
    }

    @Test
    void postReport_withoutSession_createsMinimalDocument() throws Exception {
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1), true, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(completed));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.empty());
        when(sessionRepository.save(any(InterviewSession.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(completed));
        when(inviteRepository.markReportReady(INVITE_ID)).thenReturn(1);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("REJECTED")));

        service.postReport(INVITE_ID, reportRequest());

        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(sessionRepository).save(sessionCaptor.capture());
        InterviewSession saved = sessionCaptor.getValue();
        assertThat(saved.getId()).isEqualTo(String.valueOf(INVITE_ID));
        assertThat(saved.getInviteId()).isEqualTo(INVITE_ID);
        assertThat(saved.getApplicationId()).isEqualTo(APP_ID);
        assertThat(saved.getStatus()).isEqualTo("COMPLETED");
        assertThat(saved.getItems()).isEmpty();
        assertThat(saved.getReport()).containsEntry("suggestion", "HIRE");
        // 投递非 INTERVIEW_DONE：不追加 timeline
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void postReport_alreadyReady_isIdempotent() throws Exception {
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1), true, true);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(completed));
        InterviewSession existing = new InterviewSession();
        existing.setId(String.valueOf(INVITE_ID));
        existing.setInviteId(INVITE_ID);
        existing.setStatus("COMPLETED");
        existing.setItems(new ArrayList<>());
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(existing));
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(completed));

        ReportPostResponse resp = service.postReport(INVITE_ID, reportRequest());

        assertThat(resp.reportReady()).isTrue();
        verify(inviteRepository, never()).markReportReady(anyLong());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void postReport_invalidBody_throws10002() {
        assertThatThrownBy(() -> service.postReport(INVITE_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.postReport(INVITE_ID,
                new ReportPostRequest(objectMapper.createArrayNode(), null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(inviteRepository, sessionRepository);
    }

    // ------------------------------------------------------------------
    // 详情 / 列表
    // ------------------------------------------------------------------

    @Test
    void detail_seekerView_neverExposesReportOrScores() throws Exception {
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1), true, true);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(completed));
        when(lazyExpiryService.expireInviteIfDue(completed)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEW_DONE")));

        Object view = service.detail(SEEKER_UID, "SEEKER", null, INVITE_ID);

        assertThat(view).isInstanceOf(InviteSeekerView.class);
        String json = objectMapper.writeValueAsString(view);
        assertThat(json)
                .doesNotContain("\"report\"").doesNotContain("overallScore").doesNotContain("itemScores")
                .doesNotContain("sessionProgress").doesNotContain("seekerName");
        assertThat(json).contains("\"status\":\"COMPLETED\"").contains("\"reportReady\":true");
        verifyNoInteractions(sessionRepository, companyClient);
    }

    @Test
    void detail_hrView_includesSeekerNameProgressReportAndItems() throws Exception {
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1), true, true);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(completed));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(lazyExpiryService.expireInviteIfDue(completed)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEW_DONE")));
        InterviewSession session = new InterviewSession();
        session.setId(String.valueOf(INVITE_ID));
        session.setInviteId(INVITE_ID);
        session.setStatus("COMPLETED");
        session.setCompletedAt("2026-12-21T10:30:00+08:00");
        List<InterviewSessionItem> items = new ArrayList<>();
        items.add(new InterviewSessionItem(0, "请介绍 JVM 内存模型", "专业能力", "回答内容", "那垃圾回收呢？",
                "追问回答", List.of("interview/audio/500/a.wav")));
        session.setItems(items);
        session.setReport(Map.of("overallScore", 82, "suggestion", "HIRE"));
        session.setItemScores(List.of(Map.of("index", 0, "dimension", "专业能力", "score", 85)));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(session));

        Object view = service.detail(HR_UID, "HR", HR_AUTH, INVITE_ID);

        assertThat(view).isInstanceOf(InviteHrView.class);
        InviteHrView hr = (InviteHrView) view;
        assertThat(hr.seekerName()).isEqualTo("张三");
        assertThat(hr.sessionProgress()).isNotNull();
        assertThat(hr.sessionProgress().answeredCount()).isEqualTo(1);
        assertThat(hr.sessionProgress().total()).isEqualTo(1);
        assertThat(hr.sessionProgress().completedAt()).isEqualTo(OffsetDateTime.parse("2026-12-21T10:30:00+08:00"));
        assertThat(hr.report()).containsEntry("overallScore", 82);
        assertThat(hr.items()).hasSize(1);
        assertThat(hr.items().get(0).followupQuestion()).isEqualTo("那垃圾回收呢？");
        assertThat(hr.itemScores()).hasSize(1);
    }

    @Test
    void detail_hrView_reportNotReady_reportIsNull() {
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1), true, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(completed));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(lazyExpiryService.expireInviteIfDue(completed)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEW_DONE")));
        InterviewSession session = new InterviewSession();
        session.setItems(new ArrayList<>());
        session.setReport(Map.of("overallScore", 1));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(session));

        InviteHrView hr = (InviteHrView) service.detail(HR_UID, "HR", HR_AUTH, INVITE_ID);

        assertThat(hr.report()).isNull();
        assertThat(hr.items()).isNull();
        assertThat(hr.sessionProgress()).isNotNull();
    }

    @Test
    void detail_hrOtherCompany_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pendingInvite()));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.detail(HR_UID, "HR", HR_AUTH, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(sessionRepository);
    }

    @Test
    void detail_seekerOther_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pendingInvite()));

        assertThatThrownBy(() -> service.detail(OTHER_UID, "SEEKER", null, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(lazyExpiryService);
    }

    @Test
    void detail_missing_throws40040() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail(SEEKER_UID, "SEEKER", null, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40040));
    }

    @Test
    void detail_seekerExpiredInvite_lazyExpiresAndReturnsExpiredStatus() {
        InterviewInvite pending = pendingInvite();
        InterviewInvite expired = invite("EXPIRED", pending.confirmDeadline(), pending.answerDeadline(), false, false);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending), Optional.of(expired));
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(true);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INVITED")));

        InviteSeekerView view = (InviteSeekerView) service.detail(SEEKER_UID, "SEEKER", null, INVITE_ID);

        assertThat(view.status()).isEqualTo("EXPIRED");
    }

    @Test
    void listMine_lazyExpiresAndMapsItems() {
        OffsetDateTime now = OffsetDateTime.now();
        InviteSeekerListRow row = new InviteSeekerListRow(INVITE_ID, APP_ID, "Java后端", "某某科技", "PENDING",
                "请按时参加", "Java基础", now.plusDays(1), now.plusDays(3), false, false, now);
        when(inviteRepository.countBySeeker(SEEKER_UID)).thenReturn(1L);
        when(inviteRepository.findBySeeker(SEEKER_UID, 10, 0L)).thenReturn(List.of(row));

        PageResult<InviteSeekerListItem> page = service.listMine(SEEKER_UID, 1, 10);

        verify(lazyExpiryService).expireDueInvitesForSeeker(SEEKER_UID);
        assertThat(page.total()).isEqualTo(1);
        InviteSeekerListItem item = page.items().get(0);
        assertThat(item.jobTitle()).isEqualTo("Java后端");
        assertThat(item.companyName()).isEqualTo("某某科技");
        assertThat(item.status()).isEqualTo("PENDING");
        assertThat(item.focus()).isEqualTo("Java基础");
    }

    @Test
    void listForHr_invalidStatus_throws10002BeforeCompanyLookup() {
        assertThatThrownBy(() -> service.listForHr(HR_UID, HR_AUTH, "BAD", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(companyClient, inviteRepository);
    }

    @Test
    void listForHr_lazyExpiresForCompanyAndMapsItems() {
        OffsetDateTime now = OffsetDateTime.now();
        InviteHrListRow row = new InviteHrListRow(INVITE_ID, APP_ID, JOB_ID, "Java后端", SEEKER_UID, "张三",
                "PENDING", now.plusDays(1), now.plusDays(3), false, false, now);
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(inviteRepository.countByCompany(COMPANY_ID, "PENDING")).thenReturn(1L);
        when(inviteRepository.findByCompany(COMPANY_ID, "PENDING", 10, 0L)).thenReturn(List.of(row));

        PageResult<InviteHrListItem> page = service.listForHr(HR_UID, HR_AUTH, "PENDING", 1, 10);

        verify(lazyExpiryService).expireDueInvitesForCompany(COMPANY_ID);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items().get(0).seekerName()).isEqualTo("张三");
        assertThat(page.items().get(0).jobId()).isEqualTo(JOB_ID);
    }

    @Test
    void listForHr_hrWithoutCompany_returnsEmptyPage() {
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(null);

        PageResult<InviteHrListItem> page = service.listForHr(HR_UID, HR_AUTH, null, 1, 10);

        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
        verifyNoInteractions(lazyExpiryService, inviteRepository);
    }
}
