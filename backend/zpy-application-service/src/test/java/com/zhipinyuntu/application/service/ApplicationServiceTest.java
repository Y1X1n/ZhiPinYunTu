package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.client.JobClient;
import com.zhipinyuntu.application.client.JobSnapshot;
import com.zhipinyuntu.application.client.ResumeClient;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.Conversation;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.Offer;
import com.zhipinyuntu.application.dto.ApplicationHrDetail;
import com.zhipinyuntu.application.dto.ApplicationHrListItem;
import com.zhipinyuntu.application.dto.ApplicationSeekerDetail;
import com.zhipinyuntu.application.dto.ApplicationSeekerListItem;
import com.zhipinyuntu.application.dto.ApplicationTimelineItem;
import com.zhipinyuntu.application.dto.ApplyRequest;
import com.zhipinyuntu.application.dto.MatchResultRequest;
import com.zhipinyuntu.application.dto.MatchResultResponse;
import com.zhipinyuntu.application.dto.MatchStatusRequest;
import com.zhipinyuntu.application.dto.MatchStatusResponse;
import com.zhipinyuntu.application.dto.RejectRequest;
import com.zhipinyuntu.application.event.ApplicationSubmittedPayload;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.ConversationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.OfferRepository;
import com.zhipinyuntu.application.repository.TimelineRepository;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ApplicationService 单测：投递流程（防重 40001 / 职位 40002·40010 / 简历 41001·20003 / 事件与通知）、
 * 详情视角隔离（求职者无评分）、HR 归属（20003）、状态守卫（40003）、
 * match-status / match-result 状态机（幂等、终态不覆盖）。
 */
@ExtendWith(MockitoExtension.class)
class ApplicationServiceTest {

    private static final long SEEKER_UID = 11L;
    private static final long HR_UID = 7L;
    private static final long COMPANY_ID = 5L;
    private static final long JOB_ID = 100L;
    private static final long APP_ID = 1001L;
    private static final String RESUME_ID = "11111111-1111-1111-1111-111111111111";
    private static final String SEEKER_AUTH = "Bearer seeker-token";
    private static final String HR_AUTH = "Bearer hr-token";

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Mock
    private ApplicationRepository applicationRepository;
    @Mock
    private TimelineRepository timelineRepository;
    @Mock
    private JobClient jobClient;
    @Mock
    private ResumeClient resumeClient;
    @Mock
    private CompanyClient companyClient;
    @Mock
    private EventPublisher eventPublisher;
    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private InterviewInviteRepository inviteRepository;
    @Mock
    private OfferRepository offerRepository;
    @Mock
    private LazyExpiryService lazyExpiryService;

    private ApplicationService service;

    @BeforeEach
    void setUp() {
        service = new ApplicationService(applicationRepository, timelineRepository, jobClient, resumeClient,
                companyClient, eventPublisher, conversationRepository, inviteRepository, offerRepository,
                lazyExpiryService, objectMapper, directTransactionManager());
    }

    private static PlatformTransactionManager directTransactionManager() {
        return new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                // no-op
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                // no-op
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                // no-op
            }
        };
    }

    private JsonNode resumeNode() {
        try {
            return objectMapper.readTree("""
                    {"id":"11111111-1111-1111-1111-111111111111","userId":11,"isDefault":true,
                     "basic":{"name":"张三","phone":"13900000000","email":"zs@example.com"},
                     "intent":{"expectedCity":"上海","expectedCategory":"Java开发"},
                     "skills":["Java","Spring Boot"],"selfEvaluation":"踏实"}
                    """);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private JobSnapshot jobSnapshot(String status) {
        try {
            return new JobSnapshot(JOB_ID, HR_UID, COMPANY_ID, "某某科技", "Java后端", "负责后端开发",
                    objectMapper.readTree("{\"skills\":[\"Java\"],\"dimensions\":[],\"summary\":\"s\"}"),
                    "上海", "Java", "FULL_TIME", 20000, 35000, false, "3-5年", "本科", status);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Application application(String status, String matchStatus, Integer score) {
        try {
            OffsetDateTime now = OffsetDateTime.now();
            return new Application(APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, RESUME_ID, resumeNode(), "Java后端",
                    "某某科技", status, "APPLY", score,
                    score == null ? null : objectMapper.readTree("{\"skill\":80,\"experience\":75,\"education\":70,\"salary\":85,\"city\":90}"),
                    score == null ? null : "匹配理由", matchStatus, 0, now, now);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ------------------------------------------------------------------
    // 投递
    // ------------------------------------------------------------------

    @Test
    void create_success_insertsTimelinePublishesEventNotifiesHrAndApplyCount() {
        when(jobClient.getJob(JOB_ID)).thenReturn(jobSnapshot("PUBLISHED"));
        when(resumeClient.getResume(RESUME_ID, SEEKER_AUTH)).thenReturn(resumeNode());
        when(applicationRepository.insert(eq(JOB_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(RESUME_ID),
                anyString(), eq("Java后端"), eq("某某科技"))).thenReturn(Optional.of(APP_ID));
        Application created = application("SUBMITTED", "PENDING", null);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(created));
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of(
                new com.zhipinyuntu.application.dto.ApplicationTimelineItem(null, "SUBMITTED", "USER", null,
                        created.createdAt())));

        ApplicationHrDetail result = service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID));

        verify(timelineRepository).insert(APP_ID, null, "SUBMITTED", "USER", SEEKER_UID, null);
        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publish(eq("zpy.application.submitted"), eq("application.submitted"),
                payloadCaptor.capture());
        ApplicationSubmittedPayload payload = (ApplicationSubmittedPayload) payloadCaptor.getValue();
        assertThat(payload.applicationId()).isEqualTo(APP_ID);
        assertThat(payload.seekerUserId()).isEqualTo(SEEKER_UID);
        assertThat(payload.job().id()).isEqualTo(JOB_ID);
        assertThat(payload.job().title()).isEqualTo("Java后端");
        assertThat(payload.job().companyName()).isEqualTo("某某科技");
        assertThat(payload.job().description()).isEqualTo("负责后端开发");
        assertThat(payload.job().hrUserId()).isEqualTo(HR_UID);
        assertThat(payload.job().city()).isEqualTo("上海");
        assertThat(payload.job().salaryMin()).isEqualTo(20000);
        assertThat(payload.job().salaryMax()).isEqualTo(35000);
        assertThat(payload.resume().path("basic").path("name").asText()).isEqualTo("张三");
        verify(eventPublisher).notifyUser(HR_UID, "APPLICATION_NEW", "收到新的投递", "有候选人投递了《Java后端》");
        verify(jobClient).incrementApplyCount(JOB_ID);
        assertThat(result.id()).isEqualTo(APP_ID);
        assertThat(result.status()).isEqualTo("SUBMITTED");
        assertThat(result.matchStatus()).isEqualTo("PENDING");
        assertThat(result.seekerUserId()).isEqualTo(SEEKER_UID);
        assertThat(result.seekerName()).isEqualTo("张三");
        assertThat(result.timeline()).hasSize(1);
        assertThat(result.matchScore()).isNull();
    }

    @Test
    void create_duplicate_throws40001_noTimelineNoEventNoNotify() {
        when(jobClient.getJob(JOB_ID)).thenReturn(jobSnapshot("PUBLISHED"));
        when(resumeClient.getResume(RESUME_ID, SEEKER_AUTH)).thenReturn(resumeNode());
        when(applicationRepository.insert(eq(JOB_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(RESUME_ID),
                anyString(), eq("Java后端"), eq("某某科技"))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40001));
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
        verify(jobClient, never()).incrementApplyCount(anyLong());
    }

    @Test
    void create_jobNotPublished_throws40002() {
        when(jobClient.getJob(JOB_ID)).thenReturn(jobSnapshot("PAUSED"));

        assertThatThrownBy(() -> service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40002));
        verifyNoInteractions(resumeClient);
        verify(applicationRepository, never()).insert(anyLong(), anyLong(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void create_jobNotFound_propagates40010() {
        when(jobClient.getJob(JOB_ID)).thenThrow(new BizException(com.zhipinyuntu.application.error.ApplicationErrorCode.JOB_NOT_FOUND));

        assertThatThrownBy(() -> service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(resumeClient);
    }

    @Test
    void create_resumeNotOwned_propagates20003() {
        when(jobClient.getJob(JOB_ID)).thenReturn(jobSnapshot("PUBLISHED"));
        when(resumeClient.getResume(RESUME_ID, SEEKER_AUTH))
                .thenThrow(new BizException(com.zhipinyuntu.common.error.CommonErrorCode.FORBIDDEN));

        assertThatThrownBy(() -> service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(applicationRepository, never()).insert(anyLong(), anyLong(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void create_resumeNotFound_propagates41001() {
        when(jobClient.getJob(JOB_ID)).thenReturn(jobSnapshot("PUBLISHED"));
        when(resumeClient.getResume(RESUME_ID, SEEKER_AUTH))
                .thenThrow(new BizException(com.zhipinyuntu.application.error.ApplicationErrorCode.RESUME_NOT_FOUND));

        assertThatThrownBy(() -> service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41001));
    }

    @Test
    void create_bestEffortFailures_doNotBreakCreation() {
        when(jobClient.getJob(JOB_ID)).thenReturn(jobSnapshot("PUBLISHED"));
        when(resumeClient.getResume(RESUME_ID, SEEKER_AUTH)).thenReturn(resumeNode());
        when(applicationRepository.insert(eq(JOB_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(RESUME_ID),
                anyString(), eq("Java后端"), eq("某某科技"))).thenReturn(Optional.of(APP_ID));
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("SUBMITTED", "PENDING", null)));
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of());
        doThrow(new RuntimeException("kafka down")).when(eventPublisher).publish(anyString(), anyString(), any());
        doThrow(new RuntimeException("kafka down")).when(eventPublisher).notifyUser(anyLong(), anyString(), anyString(), anyString());
        doThrow(new RuntimeException("job down")).when(jobClient).incrementApplyCount(anyLong());

        ApplicationHrDetail result = service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID));

        assertThat(result.id()).isEqualTo(APP_ID);
        assertThat(result.status()).isEqualTo("SUBMITTED");
    }

    @Test
    void create_missingHrUserId_skipsHrNotification() {
        JobSnapshot job = jobSnapshot("PUBLISHED");
        JobSnapshot noHr = new JobSnapshot(job.id(), null, job.companyId(), job.companyName(), job.title(),
                job.description(), job.profile(), job.city(), job.category(), job.workType(), job.salaryMin(),
                job.salaryMax(), job.salaryNegotiable(), job.experience(), job.education(), job.status());
        when(jobClient.getJob(JOB_ID)).thenReturn(noHr);
        when(resumeClient.getResume(RESUME_ID, SEEKER_AUTH)).thenReturn(resumeNode());
        when(applicationRepository.insert(eq(JOB_ID), eq(COMPANY_ID), eq(SEEKER_UID), eq(RESUME_ID),
                anyString(), eq("Java后端"), eq("某某科技"))).thenReturn(Optional.of(APP_ID));
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("SUBMITTED", "PENDING", null)));
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of());

        service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, RESUME_ID));

        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
        verify(eventPublisher).publish(eq("zpy.application.submitted"), eq("application.submitted"), any());
    }

    // ------------------------------------------------------------------
    // 列表 / 详情
    // ------------------------------------------------------------------

    @Test
    void listMine_returnsItemsWithoutMatchScore() throws Exception {
        when(applicationRepository.countMine(SEEKER_UID)).thenReturn(1L);
        when(applicationRepository.findMine(SEEKER_UID, 10, 0L))
                .thenReturn(List.of(application("TO_REVIEW", "DONE", 88)));

        PageResult<ApplicationSeekerListItem> page = service.listMine(SEEKER_UID, 1, 10);

        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).hasSize(1);
        String json = objectMapper.writeValueAsString(page.items().get(0));
        assertThat(json).doesNotContain("matchScore").doesNotContain("matchReason").doesNotContain("matchDimensions");
        assertThat(json).contains("jobTitle").contains("Java后端").contains("companyName").contains("某某科技");
    }

    @Test
    void listMine_clampsPagingAndSkipsQueryWhenEmpty() {
        when(applicationRepository.countMine(SEEKER_UID)).thenReturn(0L);

        PageResult<ApplicationSeekerListItem> page = service.listMine(SEEKER_UID, 0, 500);

        assertThat(page.page()).isEqualTo(1);
        assertThat(page.pageSize()).isEqualTo(100);
        assertThat(page.items()).isEmpty();
        verify(applicationRepository, never()).findMine(anyLong(), anyInt(), anyLong());
    }

    @Test
    void getDetail_seekerOwner_returnsViewWithoutScoreFields() throws Exception {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of());

        Object view = service.getDetail(SEEKER_UID, "SEEKER", null, APP_ID);

        assertThat(view).isInstanceOf(ApplicationSeekerDetail.class);
        String json = objectMapper.writeValueAsString(view);
        assertThat(json)
                .doesNotContain("matchScore").doesNotContain("matchReason")
                .doesNotContain("matchDimensions").doesNotContain("seekerUserId");
        assertThat(json).contains("resumeSnapshot").contains("timeline").contains("TO_REVIEW");
        verifyNoInteractions(companyClient);
    }

    @Test
    void getDetail_seekerOther_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));

        assertThatThrownBy(() -> service.getDetail(999L, "SEEKER", null, APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(timelineRepository);
    }

    @Test
    void getDetail_missing_throws40030() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getDetail(SEEKER_UID, "SEEKER", null, APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40030));
    }

    @Test
    void getDetail_hrSameCompany_returnsViewWithScore() throws Exception {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of());

        Object view = service.getDetail(HR_UID, "HR", HR_AUTH, APP_ID);

        assertThat(view).isInstanceOf(ApplicationHrDetail.class);
        ApplicationHrDetail hr = (ApplicationHrDetail) view;
        assertThat(hr.matchScore()).isEqualTo(88);
        assertThat(hr.matchReason()).isEqualTo("匹配理由");
        assertThat(hr.matchDimensions().path("skill").asInt()).isEqualTo(80);
        assertThat(hr.seekerUserId()).isEqualTo(SEEKER_UID);
        assertThat(hr.seekerName()).isEqualTo("张三");
    }

    @Test
    void getDetail_hrOtherCompany_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.getDetail(HR_UID, "HR", HR_AUTH, APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(timelineRepository, never()).findByApplicationId(anyLong());
    }

    @Test
    void getDetail_hrWithoutCompany_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(null);

        assertThatThrownBy(() -> service.getDetail(HR_UID, "HR", HR_AUTH, APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void getDetail_adminRole_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));
        assertThatThrownBy(() -> service.getDetail(1L, "ADMIN", "Bearer admin", APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void listForHr_mapsItemsAndPassesCompanyScopeWithPaging() {
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.countByCompany(COMPANY_ID, null, null)).thenReturn(1L);
        when(applicationRepository.findByCompany(COMPANY_ID, null, null, 20, 0L))
                .thenReturn(List.of(application("TO_REVIEW", "DONE", 88)));

        PageResult<ApplicationHrListItem> page = service.listForHr(HR_UID, HR_AUTH, null, null, 1, 20);

        assertThat(page.total()).isEqualTo(1);
        ApplicationHrListItem item = page.items().get(0);
        assertThat(item.seekerName()).isEqualTo("张三");
        assertThat(item.seekerUserId()).isEqualTo(SEEKER_UID);
        assertThat(item.matchScore()).isEqualTo(88);
        assertThat(item.jobTitle()).isEqualTo("Java后端");
    }

    @Test
    void listForHr_passesJobIdAndStatusFilters() {
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.countByCompany(COMPANY_ID, JOB_ID, "TO_REVIEW")).thenReturn(0L);

        PageResult<ApplicationHrListItem> page = service.listForHr(HR_UID, HR_AUTH, JOB_ID, "TO_REVIEW", 2, 10);

        assertThat(page.items()).isEmpty();
        assertThat(page.page()).isEqualTo(2);
        verify(applicationRepository, never()).findByCompany(anyLong(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void listForHr_hrWithoutCompany_returnsEmptyPage() {
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(null);

        PageResult<ApplicationHrListItem> page = service.listForHr(HR_UID, HR_AUTH, null, null, 1, 20);

        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
        verify(applicationRepository, never()).countByCompany(anyLong(), any(), any());
    }

    @Test
    void listForHr_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listForHr(HR_UID, HR_AUTH, null, "BAD", 1, 20))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(companyClient);
    }

    // ------------------------------------------------------------------
    // reject
    // ------------------------------------------------------------------

    @Test
    void reject_toReview_updatesTimelineAndNotifiesSeeker() {
        Application app = application("TO_REVIEW", "DONE", 88);
        Application rejected = application("REJECTED", "DONE", 88);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app), Optional.of(rejected));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "TO_REVIEW", "REJECTED")).thenReturn(1);
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of());

        ApplicationHrDetail result = service.reject(HR_UID, HR_AUTH, APP_ID, new RejectRequest("不合适"));

        assertThat(result.status()).isEqualTo("REJECTED");
        verify(timelineRepository).insert(APP_ID, "TO_REVIEW", "REJECTED", "HR", HR_UID, "不合适");
        verify(eventPublisher).notifyUser(SEEKER_UID, "APPLICATION_STATUS", "投递状态更新",
                "您投递的《Java后端》暂不合适");
    }

    @Test
    void reject_submitted_throws40003_andNoUpdate() {
        Application app = application("SUBMITTED", "PENDING", null);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));

        assertThatThrownBy(() -> service.reject(HR_UID, HR_AUTH, APP_ID, new RejectRequest(null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void reject_alreadyRejected_throws40003() {
        Application app = application("REJECTED", "DONE", 88);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));

        assertThatThrownBy(() -> service.reject(HR_UID, HR_AUTH, APP_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));
    }

    @Test
    void reject_otherCompany_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.reject(HR_UID, HR_AUTH, APP_ID, new RejectRequest("x")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(applicationRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void reject_missing_throws40030() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.reject(HR_UID, HR_AUTH, APP_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40030));
        verifyNoInteractions(companyClient);
    }

    @Test
    void reject_casConflict_throws40004() {
        Application app = application("TO_REVIEW", "DONE", 88);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "TO_REVIEW", "REJECTED")).thenReturn(0);

        assertThatThrownBy(() -> service.reject(HR_UID, HR_AUTH, APP_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40004));
    }

    // ------------------------------------------------------------------
    // match-status
    // ------------------------------------------------------------------

    @Test
    void matchStatus_submitted_transitionsToMatchingAndWritesTimeline() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("SUBMITTED", "PENDING", null)));
        when(applicationRepository.updateMatchRunning(APP_ID, "SUBMITTED")).thenReturn(1);

        MatchStatusResponse resp = service.matchStatus(APP_ID, new MatchStatusRequest("RUNNING"));

        assertThat(resp.id()).isEqualTo(APP_ID);
        assertThat(resp.status()).isEqualTo("MATCHING");
        assertThat(resp.matchStatus()).isEqualTo("RUNNING");
        verify(timelineRepository).insert(APP_ID, "SUBMITTED", "MATCHING", "SYSTEM", null, "进入匹配评估");
    }

    @Test
    void matchStatus_alreadyMatching_isIdempotent() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("MATCHING", "RUNNING", null)));

        MatchStatusResponse resp = service.matchStatus(APP_ID, new MatchStatusRequest("RUNNING"));

        assertThat(resp.status()).isEqualTo("MATCHING");
        assertThat(resp.matchStatus()).isEqualTo("RUNNING");
        verify(applicationRepository, never()).updateMatchRunning(anyLong(), anyString());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void matchStatus_alreadyToReview_isIdempotentNoChange() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));

        MatchStatusResponse resp = service.matchStatus(APP_ID, new MatchStatusRequest("RUNNING"));

        assertThat(resp.status()).isEqualTo("TO_REVIEW");
        assertThat(resp.matchStatus()).isEqualTo("DONE");
        verify(applicationRepository, never()).updateMatchRunning(anyLong(), anyString());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void matchStatus_missing_throws40030() {
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.matchStatus(APP_ID, new MatchStatusRequest("RUNNING")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40030));
    }

    @Test
    void matchStatus_invalidBody_throws10002() {
        assertThatThrownBy(() -> service.matchStatus(APP_ID, new MatchStatusRequest("DONE")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.matchStatus(APP_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(applicationRepository, never()).findByIdForUpdate(anyLong());
    }

    // ------------------------------------------------------------------
    // match-result
    // ------------------------------------------------------------------

    private static MatchResultRequest successResult(int score) {
        return new MatchResultRequest(true, score,
                Map.of("skill", 80, "experience", 75, "education", 70, "salary", 85, "city", 90),
                "匹配理由", null);
    }

    @Test
    void matchResult_success_submitted_advancesToReview() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("SUBMITTED", "PENDING", null)));
        when(applicationRepository.advanceToReview(APP_ID, "SUBMITTED")).thenReturn(1);

        MatchResultResponse resp = service.matchResult(APP_ID, successResult(85));

        assertThat(resp.id()).isEqualTo(APP_ID);
        assertThat(resp.status()).isEqualTo("TO_REVIEW");
        assertThat(resp.matchScore()).isEqualTo(85);
        assertThat(resp.matchStatus()).isEqualTo("DONE");
        ArgumentCaptor<String> dimsCaptor = ArgumentCaptor.forClass(String.class);
        verify(applicationRepository).updateMatchDone(eq(APP_ID), eq(85), dimsCaptor.capture(), eq("匹配理由"));
        assertThat(dimsCaptor.getValue()).contains("\"skill\":80").contains("\"city\":90");
        verify(timelineRepository).insert(APP_ID, "SUBMITTED", "TO_REVIEW", "SYSTEM", null, "匹配评估完成");
    }

    @Test
    void matchResult_success_matching_advancesToReview() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("MATCHING", "RUNNING", null)));
        when(applicationRepository.advanceToReview(APP_ID, "MATCHING")).thenReturn(1);

        MatchResultResponse resp = service.matchResult(APP_ID, successResult(70));

        assertThat(resp.status()).isEqualTo("TO_REVIEW");
        assertThat(resp.matchScore()).isEqualTo(70);
        assertThat(resp.matchStatus()).isEqualTo("DONE");
        verify(timelineRepository).insert(APP_ID, "MATCHING", "TO_REVIEW", "SYSTEM", null, "匹配评估完成");
    }

    @Test
    void matchResult_success_alreadyToReview_keepsStatusNoDuplicateTimeline() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("TO_REVIEW", "DONE", 88)));

        MatchResultResponse resp = service.matchResult(APP_ID, successResult(92));

        assertThat(resp.status()).isEqualTo("TO_REVIEW");
        assertThat(resp.matchScore()).isEqualTo(92);
        assertThat(resp.matchStatus()).isEqualTo("DONE");
        verify(applicationRepository).updateMatchDone(eq(APP_ID), eq(92), anyString(), eq("匹配理由"));
        verify(applicationRepository, never()).advanceToReview(anyLong(), anyString());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void matchResult_success_terminalRejected_doesNotOverwriteStatus() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("REJECTED", "FAILED", null)));

        MatchResultResponse resp = service.matchResult(APP_ID, successResult(60));

        assertThat(resp.status()).isEqualTo("REJECTED");
        assertThat(resp.matchScore()).isEqualTo(60);
        assertThat(resp.matchStatus()).isEqualTo("DONE");
        verify(applicationRepository, never()).advanceToReview(anyLong(), anyString());
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void matchResult_failure_submitted_setsFailedAndAdvancesToReview() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("SUBMITTED", "RUNNING", null)));
        when(applicationRepository.advanceToReview(APP_ID, "SUBMITTED")).thenReturn(1);

        MatchResultResponse resp = service.matchResult(APP_ID,
                new MatchResultRequest(false, null, null, null, "AI 超时"));

        assertThat(resp.status()).isEqualTo("TO_REVIEW");
        assertThat(resp.matchScore()).isNull();
        assertThat(resp.matchStatus()).isEqualTo("FAILED");
        verify(applicationRepository).updateMatchFailed(APP_ID);
        verify(applicationRepository, never()).updateMatchDone(anyLong(), anyInt(), any(), any());
        verify(timelineRepository).insert(APP_ID, "SUBMITTED", "TO_REVIEW", "SYSTEM", null, "匹配评估失败");
    }

    @Test
    void matchResult_failure_matching_setsFailedAndAdvancesToReview() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("MATCHING", "RUNNING", null)));
        when(applicationRepository.advanceToReview(APP_ID, "MATCHING")).thenReturn(1);

        MatchResultResponse resp = service.matchResult(APP_ID,
                new MatchResultRequest(false, null, null, null, "AI 失败"));

        assertThat(resp.status()).isEqualTo("TO_REVIEW");
        assertThat(resp.matchStatus()).isEqualTo("FAILED");
        verify(timelineRepository).insert(APP_ID, "MATCHING", "TO_REVIEW", "SYSTEM", null, "匹配评估失败");
    }

    @Test
    void matchResult_failure_alreadyToReview_noTimeline() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("TO_REVIEW", "FAILED", null)));

        MatchResultResponse resp = service.matchResult(APP_ID,
                new MatchResultRequest(false, null, null, null, "AI 失败"));

        assertThat(resp.status()).isEqualTo("TO_REVIEW");
        assertThat(resp.matchStatus()).isEqualTo("FAILED");
        verify(applicationRepository, never()).advanceToReview(anyLong(), anyString());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void matchResult_missing_throws40030() {
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.matchResult(APP_ID, successResult(80)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40030));
    }

    @Test
    void matchResult_invalidPayload_throws10002() {
        assertThatThrownBy(() -> service.matchResult(APP_ID, new MatchResultRequest(null, 80, null, "r", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.matchResult(APP_ID, new MatchResultRequest(true, null, null, "r", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.matchResult(APP_ID, new MatchResultRequest(true, 101, null, "r", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.matchResult(APP_ID, new MatchResultRequest(true, -1, null, "r", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(applicationRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void matchResult_advanceCasConflict_throws40004() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("SUBMITTED", "RUNNING", null)));
        when(applicationRepository.advanceToReview(APP_ID, "SUBMITTED")).thenReturn(0);

        assertThatThrownBy(() -> service.matchResult(APP_ID, successResult(80)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40004));
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void matchResult_successWithoutDimensionsOrReason_stillDone() {
        when(applicationRepository.findByIdForUpdate(APP_ID))
                .thenReturn(Optional.of(application("SUBMITTED", "PENDING", null)));
        when(applicationRepository.advanceToReview(APP_ID, "SUBMITTED")).thenReturn(1);

        MatchResultResponse resp = service.matchResult(APP_ID, new MatchResultRequest(true, 50, null, null, null));

        assertThat(resp.matchStatus()).isEqualTo("DONE");
        verify(applicationRepository).updateMatchDone(eq(APP_ID), eq(50), isNull(), isNull());
    }

    @Test
    void create_withMissingRequestBodyFields_throws10001() {
        assertThatThrownBy(() -> service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(null, RESUME_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        assertThatThrownBy(() -> service.create(SEEKER_UID, SEEKER_AUTH, new ApplyRequest(JOB_ID, " ")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        verifyNoInteractions(jobClient, resumeClient);
    }

    // ------------------------------------------------------------------
    // M2_CONTRACTS §1.5：reject 状态扩展 + 详情附加摘要
    // ------------------------------------------------------------------

    @Test
    void reject_invited_isAllowedAndWithdrawsPendingInvites() {
        Application app = application("INVITED", "DONE", 88);
        Application rejected = application("REJECTED", "DONE", 88);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app), Optional.of(rejected));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "REJECTED")).thenReturn(1);
        when(inviteRepository.withdrawPendingOrConfirmed(APP_ID)).thenReturn(1);
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of());

        ApplicationHrDetail result = service.reject(HR_UID, HR_AUTH, APP_ID, new RejectRequest("岗位调整"));

        assertThat(result.status()).isEqualTo("REJECTED");
        verify(inviteRepository).withdrawPendingOrConfirmed(APP_ID);
        verify(timelineRepository).insert(APP_ID, "INVITED", "REJECTED", "HR", HR_UID, "岗位调整");
        verify(eventPublisher).notifyUser(SEEKER_UID, "APPLICATION_STATUS", "投递状态更新",
                "您投递的《Java后端》暂不合适");
    }

    @Test
    void reject_interviewingAndOfferExpiredAndDeclined_areAllowed() {
        for (String status : List.of("INTERVIEWING", "OFFER_EXPIRED", "DECLINED")) {
            Application app = application(status, "DONE", 88);
            Application rejected = application("REJECTED", "DONE", 88);
            when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app), Optional.of(rejected));
            when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
            when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
            when(applicationRepository.updateStatus(APP_ID, status, "REJECTED")).thenReturn(1);

            ApplicationHrDetail result = service.reject(HR_UID, HR_AUTH, APP_ID, null);

            assertThat(result.status()).isEqualTo("REJECTED");
        }
    }

    @Test
    void reject_offerSent_throws40003AndDoesNotWithdrawInvites() {
        Application app = application("OFFER_SENT", "DONE", 88);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(app));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));

        assertThatThrownBy(() -> service.reject(HR_UID, HR_AUTH, APP_ID, new RejectRequest(null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));
        verify(inviteRepository, never()).withdrawPendingOrConfirmed(anyLong());
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
    }

    @Test
    void getDetail_hr_includesConversationLatestInviteAndOfferSummaries() {
        OffsetDateTime now = OffsetDateTime.now();
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("OFFER_SENT", "DONE", 88)));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of());
        when(conversationRepository.findByApplicationId(APP_ID))
                .thenReturn(Optional.of(new Conversation(3001L, APP_ID, HR_UID, SEEKER_UID, now, now, now)));
        InterviewInvite invite = new InterviewInvite(500L, APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, HR_UID,
                "COMPLETED", "请按时参加", "Java基础", now.minusDays(3), now.minusDays(1), "[]", true, true, now, now);
        when(inviteRepository.findLatestByApplicationId(APP_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        Offer offer = new Offer(600L, APP_ID, COMPANY_ID, SEEKER_UID, HR_UID, "Java后端", "Java后端工程师",
                "25K×14薪", null, "上海", now.plusDays(3), "欢迎加入", "SENT", now, null, now, now);
        when(offerRepository.findByApplicationId(APP_ID)).thenReturn(Optional.of(offer));
        when(lazyExpiryService.expireOfferIfDue(offer)).thenReturn(false);

        Object view = service.getDetail(HR_UID, "HR", HR_AUTH, APP_ID);

        ApplicationHrDetail hr = (ApplicationHrDetail) view;
        assertThat(hr.conversationId()).isEqualTo(3001L);
        assertThat(hr.latestInvite().id()).isEqualTo(500L);
        assertThat(hr.latestInvite().status()).isEqualTo("COMPLETED");
        assertThat(hr.latestInvite().questionsReady()).isTrue();
        assertThat(hr.latestInvite().reportReady()).isTrue();
        assertThat(hr.latestInvite().note()).isEqualTo("请按时参加");
        assertThat(hr.offer().id()).isEqualTo(600L);
        assertThat(hr.offer().position()).isEqualTo("Java后端工程师");
        assertThat(hr.offer().status()).isEqualTo("SENT");
        assertThat(hr.offer().validUntil()).isNotNull();
    }

    @Test
    void getDetail_seekerLazyExpiredInvite_reloadsApplicationAndExposesExpiredInvite() {
        OffsetDateTime now = OffsetDateTime.now();
        Application invited = application("INVITED", "DONE", 88);
        Application chatting = application("CHATTING", "DONE", 88);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(invited), Optional.of(chatting));
        InterviewInvite confirmed = new InterviewInvite(500L, APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, HR_UID,
                "CONFIRMED", null, null, now.minusDays(3), now.minusMinutes(1), "[]", true, false, now, now);
        InterviewInvite expired = new InterviewInvite(500L, APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, HR_UID,
                "EXPIRED", null, null, now.minusDays(3), now.minusMinutes(1), "[]", true, false, now, now);
        when(inviteRepository.findLatestByApplicationId(APP_ID))
                .thenReturn(Optional.of(confirmed), Optional.of(expired));
        when(lazyExpiryService.expireInviteIfDue(confirmed)).thenReturn(true);
        when(timelineRepository.findByApplicationId(APP_ID)).thenReturn(List.of(new ApplicationTimelineItem(
                "INTERVIEWING", "CHATTING", "SYSTEM", "面试邀约已过期", now)));

        Object view = service.getDetail(SEEKER_UID, "SEEKER", null, APP_ID);

        ApplicationSeekerDetail detail = (ApplicationSeekerDetail) view;
        assertThat(detail.status()).isEqualTo("CHATTING");
        assertThat(detail.latestInvite().status()).isEqualTo("EXPIRED");
        assertThat(detail.offer()).isNull();
        assertThat(detail.conversationId()).isNull();
        assertThat(detail.timeline()).hasSize(1);
    }
}
