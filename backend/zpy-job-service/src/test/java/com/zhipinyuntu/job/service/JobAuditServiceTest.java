package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiVectorClient;
import com.zhipinyuntu.job.client.CompanyClient;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobReview;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.JobDetailResponse;
import com.zhipinyuntu.job.dto.ReviewQueueItem;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.repository.JobReviewRepository;
import com.zhipinyuntu.job.search.JobSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * JobAuditService 单测：审核队列默认参数 / 关键字转义 / 分页边界、审核通过（REVIEWING→PUBLISHED + ES + 通知）、
 * 驳回（→REJECTED + 原因 + 通知）、违规下架（PUBLISHED/PAUSED→OFFLINE + 通知）、非法状态 40011、缺失审核记录 40014；
 * M6：审核通过前按 company_id 反查企业状态——已冻结 30013 且不发布（不写 review / 状态、不写 ES / 渠道 / 向量 / 站内信），
 * company-service 不可用 60003 同样不发布。
 */
@ExtendWith(MockitoExtension.class)
class JobAuditServiceTest {

    private static final long ADMIN_UID = 1L;
    private static final long HR_UID = 42L;
    private static final long JOB_ID = 1001L;
    private static final long COMPANY_ID = 7L;

    @Mock
    private JobRepository jobRepository;
    @Mock
    private JobReviewRepository reviewRepository;
    @Mock
    private JobSearchService jobSearchService;
    @Mock
    private JobCache jobCache;
    @Mock
    private EventPublisher eventPublisher;
    @Mock
    private ChannelDispatchService channelDispatchService;
    @Mock
    private AiVectorClient aiVectorClient;
    @Mock
    private CompanyClient companyClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private JobAuditService service;

    @BeforeEach
    void setUp() {
        service = new JobAuditService(jobRepository, reviewRepository, jobSearchService, jobCache, eventPublisher,
                channelDispatchService, aiVectorClient, companyClient);
    }

    private static CompanyClient.CompanyInfo company(boolean frozen) {
        return new CompanyClient.CompanyInfo(COMPANY_ID, "某某科技", "互联网", "APPROVED", frozen);
    }

    private static Job job(JobStatus status, String rejectReason) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 20, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Job(JOB_ID, HR_UID, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, status, rejectReason, null, null,
                10, 3, 1, now, now);
    }

    private JsonNode json(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private JobReview review() {
        return new JobReview(500L, JOB_ID, "HIGH", json("[{\"category\":\"歧视性表述\",\"keyword\":\"限男性\",\"reason\":\"性别歧视\"}]"),
                "存在高风险表述", null, null, null, OffsetDateTime.now());
    }

    // ------------------------------------------------------------------ listReviews

    @Test
    void listReviews_defaultsToReviewingPage1PageSize10() {
        when(jobRepository.countReviewQueue("REVIEWING", null)).thenReturn(0L);

        PageResult<ReviewQueueItem> result = service.listReviews(null, 1, 10, null);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).isEmpty();
        verify(jobRepository).countReviewQueue("REVIEWING", null);
        verify(jobRepository, never()).listReviewQueue(anyString(), any(), anyInt(), anyLong());
    }

    @Test
    void listReviews_blankStatusFallsBackToReviewingAndClampsPaging() {
        ReviewQueueItem item = new ReviewQueueItem(JOB_ID, "Java后端开发工程师", "某某科技", "上海", "技术",
                15000, 25000, OffsetDateTime.now(), "HIGH", json("[]"));
        when(jobRepository.countReviewQueue("REVIEWING", null)).thenReturn(1L);
        when(jobRepository.listReviewQueue("REVIEWING", null, 100, 0L)).thenReturn(List.of(item));

        PageResult<ReviewQueueItem> result = service.listReviews("  ", 0, 500, null);

        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).containsExactly(item);
    }

    @Test
    void listReviews_keywordEscaped() {
        when(jobRepository.countReviewQueue("PUBLISHED", "%技术\\_%")).thenReturn(0L);

        PageResult<ReviewQueueItem> result = service.listReviews("published", 2, 5, " 技术_ ");

        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(5);
        verify(jobRepository).countReviewQueue("PUBLISHED", "%技术\\_%");
    }

    @Test
    void toLikePattern_escapesWildcardsAndBackslash() {
        assertThat(JobAuditService.toLikePattern("a_b\\c%d")).isEqualTo("%a\\_b\\\\c\\%d%");
        assertThat(JobAuditService.toLikePattern("  ")).isNull();
        assertThat(JobAuditService.toLikePattern(null)).isNull();
    }

    @Test
    void listReviews_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listReviews("UNKNOWN", 1, 10, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    // ------------------------------------------------------------------ getAdminJob

    @Test
    void getAdminJob_notFound_throws40010() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getAdminJob(JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void getAdminJob_returnsJobWithLatestReview() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING, null)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review()));

        JobDetailResponse result = service.getAdminJob(JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        assertThat(result.review()).isNotNull();
        assertThat(result.review().riskLevel()).isEqualTo("HIGH");
        assertThat(result.review().hitItems().get(0).path("keyword").asText()).isEqualTo("限男性");
    }

    // ------------------------------------------------------------------ approve

    @Test
    void approve_success_publishesIndexesAndNotifiesHr() {
        Job reviewing = job(JobStatus.REVIEWING, null);
        Job published = job(JobStatus.PUBLISHED, null);
        JobReview review = review();
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(reviewing));
        when(companyClient.fetchCompanyStatus(COMPANY_ID)).thenReturn(Optional.of(company(false)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));

        JobDetailResponse result = service.approve(ADMIN_UID, JOB_ID);

        assertThat(result.status()).isEqualTo("PUBLISHED");
        assertThat(result.review().decision()).isEqualTo("APPROVE");
        assertThat(result.review().reviewerId()).isEqualTo(ADMIN_UID);
        verify(companyClient).fetchCompanyStatus(COMPANY_ID);
        verify(reviewRepository).updateDecision(500L, "APPROVE", null, ADMIN_UID);
        verify(jobRepository).updateStatus(JOB_ID, "PUBLISHED", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).index(published);
        verify(eventPublisher).notifyUser(HR_UID, "JOB_REVIEW", "职位审核通过",
                "《Java后端开发工程师》已通过审核并上线");
    }

    @Test
    void approve_notReviewing_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED, null)));

        assertThatThrownBy(() -> service.approve(ADMIN_UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(companyClient, jobSearchService, eventPublisher);
    }

    @Test
    void approve_notFound_throws40010() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.approve(ADMIN_UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(companyClient);
    }

    @Test
    void approve_missingReview_throws40014() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING, null)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.approve(ADMIN_UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40014));
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
    }

    // ------------------------------------------------------------------ approve：M6 企业冻结校验

    @Test
    void approve_frozenCompany_throws30013AndDoesNotPublish() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING, null)));
        when(companyClient.fetchCompanyStatus(COMPANY_ID)).thenReturn(Optional.of(company(true)));

        assertThatThrownBy(() -> service.approve(ADMIN_UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(30013);
                    assertThat(ex.getMessage()).isEqualTo("企业已被冻结，暂不可发布职位");
                });
        // 未写审核结论 / 职位状态，未查询 review，无任何发布副作用
        verifyNoInteractions(reviewRepository);
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
        verify(jobRepository, never()).findById(anyLong());
        verifyNoInteractions(jobCache, jobSearchService, channelDispatchService, aiVectorClient, eventPublisher);
    }

    @Test
    void approve_companyServiceUnavailable_throws60003AndDoesNotPublish() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING, null)));
        when(companyClient.fetchCompanyStatus(COMPANY_ID))
                .thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试"));

        assertThatThrownBy(() -> service.approve(ADMIN_UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
        verifyNoInteractions(reviewRepository, jobCache, jobSearchService, channelDispatchService, aiVectorClient,
                eventPublisher);
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
    }

    @Test
    void approve_companyMissing_isNotTreatedAsFrozenAndPublishes() {
        // 企业不存在（Optional.empty）仅作防御性兜底，不视为冻结：照常发布
        Job reviewing = job(JobStatus.REVIEWING, null);
        Job published = job(JobStatus.PUBLISHED, null);
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(reviewing));
        when(companyClient.fetchCompanyStatus(COMPANY_ID)).thenReturn(Optional.empty());
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review()));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));

        JobDetailResponse result = service.approve(ADMIN_UID, JOB_ID);

        assertThat(result.status()).isEqualTo("PUBLISHED");
        verify(jobRepository).updateStatus(JOB_ID, "PUBLISHED", null);
        verify(jobSearchService).index(published);
    }

    @Test
    void approve_companyLookupUsesJobCompanyId() {
        // 反查使用职位所属企业 id（管理端请求不带企业信息）
        Job reviewing = new Job(JOB_ID, HR_UID, 99L, "另一家企业", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, JobStatus.REVIEWING, null, null,
                null, 10, 3, 1, OffsetDateTime.now(), OffsetDateTime.now());
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(reviewing));
        when(companyClient.fetchCompanyStatus(99L))
                .thenReturn(Optional.of(new CompanyClient.CompanyInfo(99L, "另一家企业", null, "APPROVED", true)));

        assertThatThrownBy(() -> service.approve(ADMIN_UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30013));
        verify(companyClient).fetchCompanyStatus(99L);
        verifyNoInteractions(reviewRepository);
    }

    // ------------------------------------------------------------------ reject

    @Test
    void reject_blankReason_throws10002() {
        assertThatThrownBy(() -> service.reject(ADMIN_UID, JOB_ID, "   "))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(jobRepository, eventPublisher);
    }

    @Test
    void reject_success_movesToRejectedAndNotifiesHr() {
        Job reviewing = job(JobStatus.REVIEWING, null);
        Job rejected = job(JobStatus.REJECTED, "包含歧视性表述");
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(reviewing));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review()));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(rejected));

        JobDetailResponse result = service.reject(ADMIN_UID, JOB_ID, "  包含歧视性表述 ");

        assertThat(result.status()).isEqualTo("REJECTED");
        assertThat(result.rejectReason()).isEqualTo("包含歧视性表述");
        assertThat(result.review().decision()).isEqualTo("REJECT");
        assertThat(result.review().reason()).isEqualTo("包含歧视性表述");
        verify(reviewRepository).updateDecision(500L, "REJECT", "包含歧视性表述", ADMIN_UID);
        verify(jobRepository).updateStatus(JOB_ID, "REJECTED", "包含歧视性表述");
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).delete(JOB_ID);
        verify(eventPublisher).notifyUser(HR_UID, "JOB_REVIEW", "职位审核驳回",
                "《Java后端开发工程师》被驳回：包含歧视性表述");
    }

    @Test
    void reject_notReviewing_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REJECTED, "旧原因")));

        assertThatThrownBy(() -> service.reject(ADMIN_UID, JOB_ID, "违规"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void reject_missingReview_throws40014() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING, null)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reject(ADMIN_UID, JOB_ID, "违规"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40014));
    }

    // ------------------------------------------------------------------ offline

    @Test
    void offline_published_movesToOfflineDeletesEsAndNotifiesWithReason() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED, null)));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.OFFLINE, null)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review()));

        JobDetailResponse result = service.offline(ADMIN_UID, JOB_ID, " 涉嫌虚假招聘 ");

        assertThat(result.status()).isEqualTo("OFFLINE");
        verify(jobRepository).updateStatus(JOB_ID, "OFFLINE", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).delete(JOB_ID);
        verify(eventPublisher).notifyUser(HR_UID, "JOB_REVIEW", "职位已被平台下架",
                "《Java后端开发工程师》已被平台下架，原因：涉嫌虚假招聘");
    }

    @Test
    void offline_pausedWithoutReason_movesToOfflineAndNotifiesWithoutReason() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED, null)));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.OFFLINE, null)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.offline(ADMIN_UID, JOB_ID, null);

        assertThat(result.status()).isEqualTo("OFFLINE");
        assertThat(result.review()).isNull();
        verify(eventPublisher).notifyUser(HR_UID, "JOB_REVIEW", "职位已被平台下架",
                "《Java后端开发工程师》已被平台下架");
    }

    @Test
    void offline_draft_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, null)));

        assertThatThrownBy(() -> service.offline(ADMIN_UID, JOB_ID, "违规"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(eventPublisher, jobSearchService);
    }

    @Test
    void offline_notFound_throws40010() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.offline(ADMIN_UID, JOB_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void approve_withoutHrUser_skipsNotification() {
        Job reviewing = new Job(JOB_ID, null, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, JobStatus.REVIEWING, null, null,
                null, 10, 3, 1, OffsetDateTime.now(), OffsetDateTime.now());
        Job published = new Job(JOB_ID, null, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, JobStatus.PUBLISHED, null, null,
                null, 10, 3, 2, OffsetDateTime.now(), OffsetDateTime.now());
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(reviewing));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review()));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));

        service.approve(ADMIN_UID, JOB_ID);

        verify(eventPublisher, never()).notifyUser(anyLong(), anyString(), anyString(), anyString());
        verify(jobSearchService).index(published);
    }

    // ------------------------------------------------------------------ M8 渠道分发 / 向量

    @Test
    void approve_dispatchesPublishAndEmbedsVectorAfterCommit() {
        Job reviewing = job(JobStatus.REVIEWING, null);
        Job published = job(JobStatus.PUBLISHED, null);
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(reviewing));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review()));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));

        service.approve(ADMIN_UID, JOB_ID);

        verify(channelDispatchService).dispatchPublish(published);
        verify(aiVectorClient).embedJob(published);
        verify(channelDispatchService, never()).dispatchOffline(any());
    }

    @Test
    void approve_failureDoesNotDispatchOrEmbed() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED, null)));

        assertThatThrownBy(() -> service.approve(ADMIN_UID, JOB_ID))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(channelDispatchService, aiVectorClient);
    }

    @Test
    void offline_dispatchesOfflineAndRemovesVector() {
        Job paused = job(JobStatus.PAUSED, null);
        Job offline = job(JobStatus.OFFLINE, null);
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(paused));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(offline));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        service.offline(ADMIN_UID, JOB_ID, null);

        verify(channelDispatchService).dispatchOffline(offline);
        verify(aiVectorClient).removeJob(JOB_ID);
        verify(channelDispatchService, never()).dispatchPublish(any());
    }

    @Test
    void reindexVectors_countsEmbeddedAndFailed() {
        Job first = job(JobStatus.PUBLISHED, null);
        Job second = new Job(2002L, HR_UID, 7L, "某某科技", "前端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责前端开发", null, JobStatus.PUBLISHED, null, null,
                null, 10, 3, 1, OffsetDateTime.now(), OffsetDateTime.now());
        Job third = new Job(2003L, HR_UID, 7L, "某某科技", "测试工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责测试", null, JobStatus.PUBLISHED, null, null,
                null, 10, 3, 1, OffsetDateTime.now(), OffsetDateTime.now());
        when(jobRepository.listPublished()).thenReturn(List.of(first, second, third));
        when(aiVectorClient.embedJob(first)).thenReturn(true);
        when(aiVectorClient.embedJob(second)).thenReturn(false);
        when(aiVectorClient.embedJob(third)).thenReturn(true);

        JobAuditService.ReindexResult result = service.reindexVectors();

        assertThat(result.total()).isEqualTo(3);
        assertThat(result.embedded()).isEqualTo(2);
        assertThat(result.failed()).isEqualTo(1);
    }

    @Test
    void reindexVectors_embedThrowsCountsAsFailed() {
        Job first = job(JobStatus.PUBLISHED, null);
        when(jobRepository.listPublished()).thenReturn(List.of(first));
        when(aiVectorClient.embedJob(first)).thenThrow(new IllegalStateException("boom"));

        JobAuditService.ReindexResult result = service.reindexVectors();

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.embedded()).isZero();
        assertThat(result.failed()).isEqualTo(1);
    }

    @Test
    void reindexVectors_noPublishedJobs_returnsZeros() {
        when(jobRepository.listPublished()).thenReturn(List.of());

        JobAuditService.ReindexResult result = service.reindexVectors();

        assertThat(result.total()).isZero();
        assertThat(result.embedded()).isZero();
        assertThat(result.failed()).isZero();
        verifyNoInteractions(aiVectorClient);
    }
}
