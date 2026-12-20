package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiClient;
import com.zhipinyuntu.job.client.CompanyClient;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobProfile;
import com.zhipinyuntu.job.domain.JobReview;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.CreateJobRequest;
import com.zhipinyuntu.job.dto.GenerateResponse;
import com.zhipinyuntu.job.dto.JobDetailResponse;
import com.zhipinyuntu.job.dto.JobManageCard;
import com.zhipinyuntu.job.dto.UpdateJobRequest;
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.repository.JobReviewRepository;
import com.zhipinyuntu.job.search.JobSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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
 * JobService 单测：状态机流转（DRAFT/REJECTED → REVIEWING；PUBLISHED ⇄ PAUSED；→ OFFLINE）、
 * 归属校验（20003）、非法流转（40011）、公司与描述校验（40012/30001/10002）、AI 生成失败（40013）与降级。
 */
@ExtendWith(MockitoExtension.class)
class JobServiceTest {

    private static final long UID = 42L;
    private static final long OTHER_UID = 99L;
    private static final long JOB_ID = 1001L;
    private static final long COMPANY_ID = 7L;
    private static final String AUTH = "Bearer hr-token";

    @Mock
    private JobRepository jobRepository;
    @Mock
    private JobReviewRepository reviewRepository;
    @Mock
    private CompanyClient companyClient;
    @Mock
    private AiClient aiClient;
    @Mock
    private JobSearchService jobSearchService;
    @Mock
    private JobCache jobCache;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private JobService service;

    @BeforeEach
    void setUp() {
        service = new JobService(jobRepository, reviewRepository, companyClient, aiClient,
                jobSearchService, jobCache, objectMapper);
    }

    private static Job job(JobStatus status, Long hrUserId, String description) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 20, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Job(JOB_ID, hrUserId, COMPANY_ID, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, description, null, status, null, null, null,
                10, 3, 1, now, now);
    }

    private static Job job(JobStatus status) {
        return job(status, UID, "负责后端开发");
    }

    private static CompanyClient.CompanyInfo company(String certStatus) {
        return new CompanyClient.CompanyInfo(COMPANY_ID, "某某科技", "互联网", certStatus);
    }

    private static CreateJobRequest createRequest(Integer salaryMin, Integer salaryMax) {
        return new CreateJobRequest("Java后端开发工程师", "技术", "上海", "FULL_TIME", salaryMin, salaryMax,
                false, "3-5年", "本科", 2, LocalDate.of(2027, 1, 31));
    }

    private static UpdateJobRequest updateRequest(String description, JobProfile profile) {
        return new UpdateJobRequest("Java后端开发工程师", "技术", "上海", "FULL_TIME", 15000, 25000, false,
                "3-5年", "本科", 2, LocalDate.of(2027, 1, 31), description, profile);
    }

    private JsonNode json(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ------------------------------------------------------------------ create

    @Test
    void create_success_insertsDraftWithCompanyAndHr() {
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.insert(anyLong(), anyLong(), any(), anyString(), any(), anyString(), any(),
                any(), any(), anyBoolean(), any(), any(), any(), any(), any(), anyString(), any()))
                .thenReturn(JOB_ID);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));

        JobDetailResponse result = service.create(UID, AUTH, createRequest(15000, 25000));

        assertThat(result.id()).isEqualTo(JOB_ID);
        assertThat(result.status()).isEqualTo("DRAFT");
        verify(jobRepository).insert(eq(UID), eq(COMPANY_ID), eq("某某科技"), eq("Java后端开发工程师"),
                eq("技术"), eq("上海"), eq("FULL_TIME"), eq(15000), eq(25000), eq(false), eq("3-5年"),
                eq("本科"), eq(2), isNull(), isNull(), eq("DRAFT"), eq(LocalDate.of(2027, 1, 31)));
    }

    @Test
    void create_noCompany_throws40012() {
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(UID, AUTH, createRequest(15000, 25000)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40012));
        verifyNoInteractions(jobRepository);
    }

    @Test
    void create_salaryMinGreaterThanMax_throws10002BeforeRemoteCall() {
        assertThatThrownBy(() -> service.create(UID, AUTH, createRequest(30000, 20000)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(companyClient, jobRepository);
    }

    @Test
    void create_companyServiceUnavailable_propagates60003() {
        when(companyClient.fetchMine(AUTH))
                .thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试"));

        assertThatThrownBy(() -> service.create(UID, AUTH, createRequest(15000, 25000)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    // ------------------------------------------------------------------ update

    @Test
    void update_notOwner_throws20003() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_UID, null)));

        assertThatThrownBy(() -> service.update(UID, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(jobRepository, never()).updateDraft(anyLong(), any(), any(), any(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void update_notFound_throws40010() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(UID, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void update_published_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));

        assertThatThrownBy(() -> service.update(UID, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    @Test
    void update_reviewing_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        assertThatThrownBy(() -> service.update(UID, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    @Test
    void update_draft_success_updatesFieldsAndEvictsCache() {
        JobProfile profile = new JobProfile(List.of("Java"), List.of(new JobProfile.Dimension("技能", 0.5, "熟悉 Java")), "摘要");
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));
        when(jobRepository.updateDraft(eq(JOB_ID), eq("Java后端开发工程师"), eq("技术"), eq("上海"), eq("FULL_TIME"),
                eq(15000), eq(25000), eq(false), eq("3-5年"), eq("本科"), eq(2), eq("负责后端开发"), any(), any()))
                .thenReturn(1);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.update(UID, JOB_ID, updateRequest("负责后端开发", profile));

        assertThat(result.status()).isEqualTo("DRAFT");
        verify(jobRepository).updateDraft(eq(JOB_ID), eq("Java后端开发工程师"), eq("技术"), eq("上海"),
                eq("FULL_TIME"), eq(15000), eq(25000), eq(false), eq("3-5年"), eq("本科"), eq(2),
                eq("负责后端开发"), any(JsonNode.class), eq(LocalDate.of(2027, 1, 31)));
        verify(jobCache).evict(JOB_ID);
    }

    @Test
    void update_rejected_success_allowed() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REJECTED)));
        when(jobRepository.updateDraft(anyLong(), anyString(), any(), anyString(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REJECTED)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.update(UID, JOB_ID, updateRequest("重新修改的描述", null));

        assertThat(result.status()).isEqualTo("REJECTED");
        verify(jobCache).evict(JOB_ID);
    }

    // ------------------------------------------------------------------ generate

    @Test
    void generate_nonEditable_throws40011() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(aiClient);
    }

    @Test
    void generate_notOwner_throws20003() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_UID, null)));

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void generate_success_writesDescriptionAndProfile() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        JsonNode profile = json("{\"skills\":[\"Java\"],\"dimensions\":[],\"summary\":\"摘要\"}");
        AiClient.GeneratePrompt expectedPrompt = new AiClient.GeneratePrompt("Java后端开发工程师", "技术", "上海",
                "FULL_TIME", 15000, 25000, "3-5年", "本科", 2, "某某科技", "互联网");
        when(aiClient.generate(expectedPrompt))
                .thenReturn(new AiClient.JobGenerateResult("生成的 JD 正文", profile));
        when(jobRepository.updateGenerated(JOB_ID, "生成的 JD 正文", profile)).thenReturn(1);

        GenerateResponse result = service.generate(UID, AUTH, JOB_ID);

        assertThat(result.description()).isEqualTo("生成的 JD 正文");
        assertThat(result.profile()).isEqualTo(profile);
        verify(jobRepository).updateGenerated(JOB_ID, "生成的 JD 正文", profile);
        verify(jobCache).evict(JOB_ID);
    }

    @Test
    void generate_companyServiceDown_stillGeneratesUsingJobCompanyName() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));
        when(companyClient.fetchMine(AUTH)).thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        JsonNode profile = json("{\"skills\":[\"Java\"],\"dimensions\":[],\"summary\":\"摘要\"}");
        when(aiClient.generate(new AiClient.GeneratePrompt("Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, "3-5年", "本科", 2, "某某科技", null)))
                .thenReturn(new AiClient.JobGenerateResult("生成的 JD", profile));
        when(jobRepository.updateGenerated(JOB_ID, "生成的 JD", profile)).thenReturn(1);

        GenerateResponse result = service.generate(UID, AUTH, JOB_ID);

        assertThat(result.description()).isEqualTo("生成的 JD");
    }

    @Test
    void generate_aiFailed_propagates40013() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(aiClient.generate(any())).thenThrow(new BizException(JobErrorCode.AI_GENERATE_FAILED));

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40013));
        verify(jobRepository, never()).updateGenerated(anyLong(), any(), any());
    }

    @Test
    void generate_stateChangedConcurrently_casZero_throws40011() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        JsonNode profile = json("{\"skills\":[\"Java\"],\"dimensions\":[],\"summary\":\"摘要\"}");
        when(aiClient.generate(any())).thenReturn(new AiClient.JobGenerateResult("JD", profile));
        when(jobRepository.updateGenerated(JOB_ID, "JD", profile)).thenReturn(0);

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    // ------------------------------------------------------------------ submit

    @Test
    void submit_notOwner_throws20003() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_UID, "desc")));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void submit_reviewing_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(aiClient);
    }

    @Test
    void submit_noCompany_throws40012() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, "desc")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40012));
    }

    @Test
    void submit_companyNotApproved_throws30001() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, "desc")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("REVIEWING")));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30001));
        verifyNoInteractions(aiClient);
    }

    @Test
    void submit_blankDescription_throws10002() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, "  ")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(aiClient);
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
    }

    @Test
    void submit_success_writesReviewAndMovesToReviewing() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, "负责后端开发")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        JsonNode hitItems = json("[{\"category\":\"歧视性表述\",\"keyword\":\"限男性\",\"reason\":\"性别歧视\"}]");
        when(aiClient.checkCompliance("Java后端开发工程师", "负责后端开发", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("HIGH", hitItems, "存在高风险表述")));
        when(reviewRepository.insert(JOB_ID, "HIGH", hitItems, "存在高风险表述")).thenReturn(500L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        assertThat(result.review()).isNotNull();
        assertThat(result.review().riskLevel()).isEqualTo("HIGH");
        assertThat(result.review().decision()).isNull();
        verify(jobRepository).updateStatus(JOB_ID, "REVIEWING", null);
        verify(reviewRepository).insert(JOB_ID, "HIGH", hitItems, "存在高风险表述");
    }

    @Test
    void submit_rejectedJob_canResubmitAndClearsRejectReason() {
        Job rejected = new Job(JOB_ID, UID, COMPANY_ID, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, JobStatus.REJECTED, "含违规词",
                null, null, 10, 3, 2, OffsetDateTime.now(), OffsetDateTime.now());
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(rejected));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        JsonNode noHits = objectMapper.createArrayNode();
        when(aiClient.checkCompliance("Java后端开发工程师", "负责后端开发", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("LOW", noHits, "合规")));
        when(reviewRepository.insert(JOB_ID, "LOW", noHits, "合规")).thenReturn(501L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        verify(jobRepository).updateStatus(JOB_ID, "REVIEWING", null);
    }

    @Test
    void submit_complianceUnavailable_degradesToManualReview() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, "负责后端开发")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(aiClient.checkCompliance(anyString(), anyString(), any())).thenReturn(Optional.empty());
        when(reviewRepository.insert(eq(JOB_ID), isNull(), any(), eq(JobService.COMPLIANCE_DEGRADED_SUMMARY)))
                .thenReturn(502L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        verify(reviewRepository).insert(eq(JOB_ID), isNull(), any(), eq("合规检查服务暂不可用，已转人工审核"));
        assertThat(result.review().riskLevel()).isNull();
        assertThat(result.review().summary()).isEqualTo("合规检查服务暂不可用，已转人工审核");
    }

    // ------------------------------------------------------------------ pause / resume / offline

    @Test
    void pause_published_movesToPausedAndDeletesEsDoc() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.pause(UID, JOB_ID);

        assertThat(result.status()).isEqualTo("PAUSED");
        verify(jobRepository).updateStatus(JOB_ID, "PAUSED", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).delete(JOB_ID);
    }

    @Test
    void pause_notPublished_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));

        assertThatThrownBy(() -> service.pause(UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(jobSearchService);
    }

    @Test
    void pause_notOwner_throws20003() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED, OTHER_UID, "d")));

        assertThatThrownBy(() -> service.pause(UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void resume_paused_movesToPublishedAndIndexesEs() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        Job published = job(JobStatus.PUBLISHED);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.resume(UID, JOB_ID);

        assertThat(result.status()).isEqualTo("PUBLISHED");
        verify(jobRepository).updateStatus(JOB_ID, "PUBLISHED", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).index(published);
    }

    @Test
    void resume_published_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));

        assertThatThrownBy(() -> service.resume(UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    @Test
    void offline_published_movesToOffline() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.OFFLINE)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.offline(UID, JOB_ID);

        assertThat(result.status()).isEqualTo("OFFLINE");
        verify(jobRepository).updateStatus(JOB_ID, "OFFLINE", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).delete(JOB_ID);
    }

    @Test
    void offline_paused_movesToOffline() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.OFFLINE)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.offline(UID, JOB_ID);

        assertThat(result.status()).isEqualTo("OFFLINE");
    }

    @Test
    void offline_draft_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));

        assertThatThrownBy(() -> service.offline(UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    // ------------------------------------------------------------------ mine / manage

    @Test
    void listMine_filtersByStatusAndClampsPage() {
        JobManageCard card = JobManageCard.from(job(JobStatus.PUBLISHED));
        when(jobRepository.countByHr(UID, "PUBLISHED")).thenReturn(1L);
        when(jobRepository.listByHr(UID, "PUBLISHED", 100, 100L)).thenReturn(List.of(card));

        PageResult<JobManageCard> result = service.listMine(UID, "published", 2, 500);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).containsExactly(card);
    }

    @Test
    void listMine_blankStatus_noFilter() {
        when(jobRepository.countByHr(UID, null)).thenReturn(0L);

        PageResult<JobManageCard> result = service.listMine(UID, "  ", 0, 0);

        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).isEmpty();
        verify(jobRepository, never()).listByHr(anyLong(), any(), anyInt(), anyLong());
    }

    @Test
    void listMine_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listMine(UID, "UNKNOWN", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void manage_owner_returnsJobWithLatestReview() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REJECTED)));
        JobReview review = new JobReview(500L, JOB_ID, "HIGH", json("[]"), "摘要", "REJECT", "含违规词", 1L,
                OffsetDateTime.now());
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review));

        JobDetailResponse result = service.manage(UID, JOB_ID);

        assertThat(result.id()).isEqualTo(JOB_ID);
        assertThat(result.review()).isNotNull();
        assertThat(result.review().decision()).isEqualTo("REJECT");
        assertThat(result.review().reason()).isEqualTo("含违规词");
    }

    @Test
    void manage_notOwner_throws20003() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_UID, null)));

        assertThatThrownBy(() -> service.manage(UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void manage_notFound_throws40010() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.manage(UID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void manage_withoutReview_returnsNullReview() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, UID, null)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.manage(UID, JOB_ID);

        assertThat(result.review()).isNull();
    }
}
