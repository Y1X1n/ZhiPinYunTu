package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiClient;
import com.zhipinyuntu.job.client.AiVectorClient;
import com.zhipinyuntu.job.client.CompanyClient;
import com.zhipinyuntu.job.client.RiskClient;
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
 * M5 企业归属校验（{@code job.companyId == 当前 HR 所属 companyId}：同企业成员共享 manage/PUT/generate/submit/
 * pause/resume/offline 与 mine 列表，跨企业 20003，无企业写操作 40012、mine 空分页）、
 * 非法流转（40011）、公司与描述校验（40012/30001/10002）、企业冻结（submit / resume → 30013）、AI 生成失败（40013）与降级、
 * M7 本地敏感词检测联动（本地命中抬升风险等级并合并 hitItems、blockOnHigh 40015、开关关闭忽略词库、
 * AI 降级 + 本地命中、与 AI 同词去重、无命中行为不变）。
 */
@ExtendWith(MockitoExtension.class)
class JobServiceTest {

    private static final long UID = 42L;
    private static final long MEMBER_UID = 43L;
    private static final long JOB_ID = 1001L;
    private static final long COMPANY_ID = 7L;
    private static final long OTHER_COMPANY_ID = 8L;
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
    @Mock
    private RiskClient riskClient;
    @Mock
    private ChannelDispatchService channelDispatchService;
    @Mock
    private AiVectorClient aiVectorClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private JobService service;

    @BeforeEach
    void setUp() {
        service = new JobService(jobRepository, reviewRepository, companyClient, aiClient,
                jobSearchService, jobCache, objectMapper, riskClient, channelDispatchService, aiVectorClient);
    }

    private static Job job(JobStatus status, long companyId, String description) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 20, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Job(JOB_ID, UID, companyId, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, description, null, status, null, null, null,
                10, 3, 1, now, now);
    }

    private static Job job(JobStatus status) {
        return job(status, COMPANY_ID, "负责后端开发");
    }

    private static CompanyClient.CompanyInfo company(String certStatus) {
        return company(certStatus, false);
    }

    private static CompanyClient.CompanyInfo company(String certStatus, boolean frozen) {
        return new CompanyClient.CompanyInfo(COMPANY_ID, "某某科技", "互联网", certStatus, frozen);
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

    private static RiskClient.RiskRules rules(boolean sensitiveEnabled, boolean blockOnHigh,
                                              RiskClient.SensitiveWord... words) {
        return new RiskClient.RiskRules(sensitiveEnabled, blockOnHigh, List.of(words));
    }

    private static RiskClient.SensitiveWord word(String word, String category, String level) {
        return new RiskClient.SensitiveWord(word, category, level);
    }

    // ------------------------------------------------------------------ create

    @Test
    void create_success_insertsDraftWithCreatorUidAndCompanyId() {
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.insert(anyLong(), anyLong(), any(), anyString(), any(), anyString(), any(),
                any(), any(), anyBoolean(), any(), any(), any(), any(), any(), anyString(), any()))
                .thenReturn(JOB_ID);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));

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
    void update_otherCompany_throws20003() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.update(UID, AUTH, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(jobRepository, never()).updateDraft(anyLong(), any(), any(), any(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void update_noCompany_throws40012() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(UID, AUTH, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40012));
        verify(jobRepository, never()).updateDraft(anyLong(), any(), any(), any(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void update_notFound_throws40010() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(UID, AUTH, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(companyClient);
    }

    @Test
    void update_published_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.update(UID, AUTH, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    @Test
    void update_reviewing_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.update(UID, AUTH, JOB_ID, updateRequest("desc", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    @Test
    void update_draft_success_updatesFieldsAndEvictsCache() {
        JobProfile profile = new JobProfile(List.of("Java"), List.of(new JobProfile.Dimension("技能", 0.5, "熟悉 Java")), "摘要");
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.updateDraft(eq(JOB_ID), eq("Java后端开发工程师"), eq("技术"), eq("上海"), eq("FULL_TIME"),
                eq(15000), eq(25000), eq(false), eq("3-5年"), eq("本科"), eq(2), eq("负责后端开发"), any(), any()))
                .thenReturn(1);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.update(UID, AUTH, JOB_ID, updateRequest("负责后端开发", profile));

        assertThat(result.status()).isEqualTo("DRAFT");
        verify(jobRepository).updateDraft(eq(JOB_ID), eq("Java后端开发工程师"), eq("技术"), eq("上海"),
                eq("FULL_TIME"), eq(15000), eq(25000), eq(false), eq("3-5年"), eq("本科"), eq(2),
                eq("负责后端开发"), any(JsonNode.class), eq(LocalDate.of(2027, 1, 31)));
        verify(jobCache).evict(JOB_ID);
    }

    @Test
    void update_memberOfSameCompany_allowedOnJobCreatedByOwnerHr() {
        // 职位 hr_user_id=UID（创建者），同企业成员 MEMBER_UID 的 companyId 与职位一致 → 可编辑
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.updateDraft(anyLong(), anyString(), any(), anyString(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.update(MEMBER_UID, AUTH, JOB_ID, updateRequest("成员修改", null));

        assertThat(result.id()).isEqualTo(JOB_ID);
        verify(jobRepository).updateDraft(eq(JOB_ID), eq("Java后端开发工程师"), eq("技术"), eq("上海"),
                eq("FULL_TIME"), eq(15000), eq(25000), eq(false), eq("3-5年"), eq("本科"), eq(2),
                eq("成员修改"), any(), eq(LocalDate.of(2027, 1, 31)));
    }

    @Test
    void update_rejected_success_allowed() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REJECTED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.updateDraft(anyLong(), anyString(), any(), anyString(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REJECTED)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.update(UID, AUTH, JOB_ID, updateRequest("重新修改的描述", null));

        assertThat(result.status()).isEqualTo("REJECTED");
        verify(jobCache).evict(JOB_ID);
    }

    // ------------------------------------------------------------------ generate

    @Test
    void generate_nonEditable_throws40011() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(aiClient);
    }

    @Test
    void generate_otherCompany_throws20003() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(aiClient);
    }

    @Test
    void generate_noCompany_throws40012() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40012));
        verifyNoInteractions(aiClient);
    }

    @Test
    void generate_success_writesDescriptionAndProfile() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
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
    void generate_companyServiceUnavailable_propagates60003() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
        verifyNoInteractions(aiClient);
    }

    @Test
    void generate_aiFailed_propagates40013() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(aiClient.generate(any())).thenThrow(new BizException(JobErrorCode.AI_GENERATE_FAILED));

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40013));
        verify(jobRepository, never()).updateGenerated(anyLong(), any(), any());
    }

    @Test
    void generate_stateChangedConcurrently_casZero_throws40011() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        JsonNode profile = json("{\"skills\":[\"Java\"],\"dimensions\":[],\"summary\":\"摘要\"}");
        when(aiClient.generate(any())).thenReturn(new AiClient.JobGenerateResult("JD", profile));
        when(jobRepository.updateGenerated(JOB_ID, "JD", profile)).thenReturn(0);

        assertThatThrownBy(() -> service.generate(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    // ------------------------------------------------------------------ submit

    @Test
    void submit_otherCompany_throws20003() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_COMPANY_ID, "desc")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void submit_reviewing_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(aiClient);
    }

    @Test
    void submit_noCompany_throws40012() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "desc")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40012));
    }

    @Test
    void submit_companyNotApproved_throws30001() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "desc")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("REVIEWING")));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30001));
        verifyNoInteractions(aiClient);
    }

    @Test
    void submit_frozenApprovedCompany_throws30013AndCreatesNoReview() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "负责后端开发")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED", true)));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(30013);
                    assertThat(ex.getMessage()).isEqualTo("企业已被冻结，暂不可发布职位");
                });
        verifyNoInteractions(aiClient);
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
        verifyNoInteractions(reviewRepository);
    }

    @Test
    void submit_frozenRejectedCompany_stillThrows30001ForNotApproved() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "负责后端开发")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("REVIEWING", true)));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30001));
        verifyNoInteractions(aiClient);
    }

    @Test
    void jobCompanyFrozenErrorCode_is30013() {
        assertThat(JobErrorCode.COMPANY_FROZEN.code()).isEqualTo(30013);
        assertThat(JobErrorCode.COMPANY_FROZEN.message()).isEqualTo("企业已被冻结，暂不可发布职位");
    }

    @Test
    void submit_blankDescription_throws10002() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "  ")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(aiClient);
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
    }

    @Test
    void submit_success_writesReviewAndMovesToReviewing() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "负责后端开发")));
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
    void submit_memberOfSameCompany_allowed() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "负责后端开发")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        JsonNode noHits = objectMapper.createArrayNode();
        when(aiClient.checkCompliance("Java后端开发工程师", "负责后端开发", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("LOW", noHits, "合规")));
        when(reviewRepository.insert(JOB_ID, "LOW", noHits, "合规")).thenReturn(503L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(MEMBER_UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        verify(jobRepository).updateStatus(JOB_ID, "REVIEWING", null);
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
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "负责后端开发")));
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

    // ------------------------------------------------------------------ submit：M7 本地敏感词检测联动

    @Test
    void submit_localSensitiveHit_raisesRiskLevelAndMergesHitItems() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "基础工资加日结高薪提成")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, false,
                word("日结高薪", "虚假高薪", "MEDIUM"))));
        JsonNode noHits = objectMapper.createArrayNode();
        when(aiClient.checkCompliance("Java后端开发工程师", "基础工资加日结高薪提成", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("LOW", noHits, "合规")));
        JsonNode expectedHits = json("""
                [{"category":"虚假高薪","keyword":"日结高薪","reason":"命中平台敏感词库（中风险）"}]
                """);
        when(reviewRepository.insert(JOB_ID, "MEDIUM", expectedHits, "合规；本地敏感词检测命中 1 项"))
                .thenReturn(601L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        assertThat(result.review().riskLevel()).isEqualTo("MEDIUM");
        assertThat(result.review().summary()).isEqualTo("合规；本地敏感词检测命中 1 项");
        assertThat(result.review().hitItems()).isEqualTo(expectedHits);
        verify(reviewRepository).insert(JOB_ID, "MEDIUM", expectedHits, "合规；本地敏感词检测命中 1 项");
        verify(jobRepository).updateStatus(JOB_ID, "REVIEWING", null);
    }

    @Test
    void submit_localHitMatchesTitle_caseInsensitive() {
        // 标题命中同样参与匹配（title + "\n" + description），大小写不敏感
        Job job = new Job(JOB_ID, UID, COMPANY_ID, "某某科技", "VIP 理财顾问", "金融", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责客户服务", null, JobStatus.DRAFT, null, null, null,
                10, 3, 1, OffsetDateTime.now(), OffsetDateTime.now());
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, false,
                word("vip", "夸大承诺", "MEDIUM"))));
        JsonNode noHits = objectMapper.createArrayNode();
        when(aiClient.checkCompliance("VIP 理财顾问", "负责客户服务", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("LOW", noHits, "合规")));
        JsonNode expectedHits = json("""
                [{"category":"夸大承诺","keyword":"vip","reason":"命中平台敏感词库（中风险）"}]
                """);
        when(reviewRepository.insert(JOB_ID, "MEDIUM", expectedHits, "合规；本地敏感词检测命中 1 项"))
                .thenReturn(606L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.review().riskLevel()).isEqualTo("MEDIUM");
        assertThat(result.review().hitItems()).isEqualTo(expectedHits);
    }

    @Test
    void submit_localHitDuplicatesAiKeyword_dedupedCaseInsensitively() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "提供 VIP 专属服务")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, false,
                word("vip", "夸大承诺", "HIGH"))));
        JsonNode aiHits = json("[{\"category\":\"夸大承诺\",\"keyword\":\"VIP\",\"reason\":\"AI 命中\"}]");
        when(aiClient.checkCompliance("Java后端开发工程师", "提供 VIP 专属服务", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("LOW", aiHits, "存在命中项")));
        JsonNode expectedHits = json("[{\"category\":\"夸大承诺\",\"keyword\":\"VIP\",\"reason\":\"AI 命中\"}]");
        when(reviewRepository.insert(JOB_ID, "HIGH", expectedHits, "存在命中项；本地敏感词检测命中 1 项"))
                .thenReturn(602L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        // 本地 HIGH 抬升 AI LOW；重复词（忽略大小写）不追加，仅保留 AI 命中项
        assertThat(result.review().riskLevel()).isEqualTo("HIGH");
        assertThat(result.review().hitItems()).hasSize(1);
        assertThat(result.review().hitItems()).isEqualTo(expectedHits);
        assertThat(result.review().summary()).isEqualTo("存在命中项；本地敏感词检测命中 1 项");
    }

    @Test
    void submit_blockOnHighWithHighRiskHit_throws40015WithoutAiOrReview() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "日结高薪，先交押金，刷单兼职")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, true,
                word("刷单兼职", "传销刷单", "HIGH"),
                word("交押金", "违规收费", "HIGH"),
                word("日结高薪", "虚假高薪", "MEDIUM"))));

        assertThatThrownBy(() -> service.submit(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(40015);
                    assertThat(ex.getMessage()).isEqualTo("职位内容包含高风险敏感词（刷单兼职、交押金），请修改后重试");
                });
        verifyNoInteractions(aiClient);
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
        verifyNoInteractions(reviewRepository);
    }

    @Test
    void submit_blockOnHighWithoutHighHit_allowsSubmit() {
        // 仅命中中风险词时不拦截
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "日结高薪")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, true,
                word("日结高薪", "虚假高薪", "MEDIUM"))));
        JsonNode noHits = objectMapper.createArrayNode();
        when(aiClient.checkCompliance("Java后端开发工程师", "日结高薪", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("LOW", noHits, "合规")));
        JsonNode expectedHits = json("""
                [{"category":"虚假高薪","keyword":"日结高薪","reason":"命中平台敏感词库（中风险）"}]
                """);
        when(reviewRepository.insert(JOB_ID, "MEDIUM", expectedHits, "合规；本地敏感词检测命中 1 项"))
                .thenReturn(607L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        verify(jobRepository).updateStatus(JOB_ID, "REVIEWING", null);
    }

    @Test
    void submit_sensitiveDisabled_ignoresWordList() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "日结高薪刷单兼职")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(false, true,
                word("刷单兼职", "传销刷单", "HIGH"))));
        JsonNode noHits = objectMapper.createArrayNode();
        when(aiClient.checkCompliance("Java后端开发工程师", "日结高薪刷单兼职", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("LOW", noHits, "合规")));
        when(reviewRepository.insert(JOB_ID, "LOW", noHits, "合规")).thenReturn(603L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        assertThat(result.review().riskLevel()).isEqualTo("LOW");
        assertThat(result.review().hitItems()).isEmpty();
        assertThat(result.review().summary()).isEqualTo("合规");
        verify(reviewRepository).insert(JOB_ID, "LOW", noHits, "合规");
    }

    @Test
    void submit_aiDegradedWithLocalHits_keepsLocalSummaryAndRiskLevel() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "日结高薪躺赚")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, false,
                word("日结高薪", "虚假高薪", "MEDIUM"),
                word("躺赚", "夸大承诺", "LOW"))));
        when(aiClient.checkCompliance(anyString(), anyString(), any())).thenReturn(Optional.empty());
        JsonNode expectedHits = json("""
                [{"category":"虚假高薪","keyword":"日结高薪","reason":"命中平台敏感词库（中风险）"},
                 {"category":"夸大承诺","keyword":"躺赚","reason":"命中平台敏感词库（低风险）"}]
                """);
        when(reviewRepository.insert(JOB_ID, "MEDIUM", expectedHits,
                "合规检查服务暂不可用，已转人工审核（本地敏感词命中 2 项）")).thenReturn(604L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("REVIEWING");
        assertThat(result.review().riskLevel()).isEqualTo("MEDIUM");
        assertThat(result.review().summary()).isEqualTo("合规检查服务暂不可用，已转人工审核（本地敏感词命中 2 项）");
        assertThat(result.review().hitItems()).isEqualTo(expectedHits);
        verify(jobRepository).updateStatus(JOB_ID, "REVIEWING", null);
    }

    @Test
    void submit_aiDegradedNoLocalHit_keepsDegradedSummary() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "负责后端开发")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, true,
                word("刷单兼职", "传销刷单", "HIGH"))));
        when(aiClient.checkCompliance(anyString(), anyString(), any())).thenReturn(Optional.empty());
        JsonNode noHits = objectMapper.createArrayNode();
        when(reviewRepository.insert(eq(JOB_ID), isNull(), eq(noHits), eq(JobService.COMPLIANCE_DEGRADED_SUMMARY)))
                .thenReturn(605L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.review().riskLevel()).isNull();
        assertThat(result.review().summary()).isEqualTo(JobService.COMPLIANCE_DEGRADED_SUMMARY);
        assertThat(result.review().hitItems()).isEmpty();
    }

    @Test
    void submit_rulesPresentNoLocalHit_behavesAsBefore() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, "负责后端开发")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(riskClient.fetchRules()).thenReturn(Optional.of(rules(true, true,
                word("刷单兼职", "传销刷单", "HIGH"))));
        JsonNode aiHits = json("[{\"category\":\"歧视性表述\",\"keyword\":\"限男性\",\"reason\":\"性别歧视\"}]");
        when(aiClient.checkCompliance("Java后端开发工程师", "负责后端开发", "某某科技"))
                .thenReturn(Optional.of(new AiClient.ComplianceResult("HIGH", aiHits, "存在高风险表述")));
        when(reviewRepository.insert(JOB_ID, "HIGH", aiHits, "存在高风险表述")).thenReturn(608L);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobDetailResponse result = service.submit(UID, AUTH, JOB_ID);

        assertThat(result.review().riskLevel()).isEqualTo("HIGH");
        assertThat(result.review().summary()).isEqualTo("存在高风险表述");
        assertThat(result.review().hitItems()).isEqualTo(aiHits);
        verify(reviewRepository).insert(JOB_ID, "HIGH", aiHits, "存在高风险表述");
    }

    @Test
    void jobSensitiveBlockedErrorCode_is40015() {
        assertThat(JobErrorCode.JOB_SENSITIVE_BLOCKED.code()).isEqualTo(40015);
        assertThat(JobErrorCode.JOB_SENSITIVE_BLOCKED.message()).isEqualTo("职位内容包含高风险敏感词，请修改后重试");
    }

    // ------------------------------------------------------------------ pause / resume / offline

    @Test
    void pause_published_movesToPausedAndDeletesEsDoc() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.pause(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("PAUSED");
        verify(jobRepository).updateStatus(JOB_ID, "PAUSED", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).delete(JOB_ID);
    }

    @Test
    void pause_notPublished_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.pause(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(jobSearchService);
    }

    @Test
    void pause_otherCompany_throws20003() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.PUBLISHED, OTHER_COMPANY_ID, "d")));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.pause(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(jobSearchService);
    }

    @Test
    void pause_noCompany_throws40012() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.pause(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40012));
        verifyNoInteractions(jobSearchService);
    }

    @Test
    void pause_memberOfSameCompany_canOperateOwnerCreatedJob() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.pause(MEMBER_UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("PAUSED");
        verify(jobRepository).updateStatus(JOB_ID, "PAUSED", null);
    }

    @Test
    void resume_paused_movesToPublishedAndIndexesEs() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        Job published = job(JobStatus.PUBLISHED);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.resume(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("PUBLISHED");
        verify(jobRepository).updateStatus(JOB_ID, "PUBLISHED", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).index(published);
    }

    @Test
    void resume_published_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.resume(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    @Test
    void resume_frozenCompany_throws30013AndKeepsPaused() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED", true)));

        assertThatThrownBy(() -> service.resume(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(30013);
                    assertThat(ex.getMessage()).isEqualTo("企业已被冻结，暂不可发布职位");
                });
        // 状态保持 PAUSED，无任何重新上架副作用（ES / 缓存 / 渠道 PUBLISH / 向量）
        verify(jobRepository, never()).updateStatus(anyLong(), anyString(), any());
        verify(jobRepository, never()).findById(anyLong());
        verifyNoInteractions(jobCache, jobSearchService, channelDispatchService, aiVectorClient);
    }

    @Test
    void resume_notFrozenCompany_publishesAndDispatches() {
        Job paused = job(JobStatus.PAUSED);
        Job published = job(JobStatus.PUBLISHED);
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(paused));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED", false)));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.resume(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("PUBLISHED");
        verify(jobRepository).updateStatus(JOB_ID, "PUBLISHED", null);
        verify(jobSearchService).index(published);
        verify(channelDispatchService).dispatchPublish(published);
        verify(aiVectorClient).embedJob(published);
    }

    @Test
    void resume_frozenCompany_notPaused_stillThrows40011() {
        // 状态校验先于冻结校验：非 PAUSED 职位即使企业冻结也返回 40011
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED", true)));

        assertThatThrownBy(() -> service.resume(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(jobSearchService);
    }

    @Test
    void offline_published_movesToOffline() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.OFFLINE)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.offline(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("OFFLINE");
        verify(jobRepository).updateStatus(JOB_ID, "OFFLINE", null);
        verify(jobCache).evict(JOB_ID);
        verify(jobSearchService).delete(JOB_ID);
    }

    @Test
    void offline_paused_movesToOffline() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.OFFLINE)));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.offline(UID, AUTH, JOB_ID);

        assertThat(result.status()).isEqualTo("OFFLINE");
    }

    @Test
    void offline_draft_throws40011() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.offline(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
    }

    @Test
    void offline_otherCompany_throws20003() {
        when(jobRepository.findByIdForUpdate(JOB_ID))
                .thenReturn(Optional.of(job(JobStatus.PUBLISHED, OTHER_COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.offline(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    // ------------------------------------------------------------------ mine / manage

    @Test
    void listMine_filtersByCompanyIdStatusAndClampsPage() {
        JobManageCard card = JobManageCard.from(job(JobStatus.PUBLISHED));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.countByCompany(COMPANY_ID, "PUBLISHED")).thenReturn(1L);
        when(jobRepository.listByCompany(COMPANY_ID, "PUBLISHED", 100, 100L)).thenReturn(List.of(card));

        PageResult<JobManageCard> result = service.listMine(UID, AUTH, "published", 2, 500);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).containsExactly(card);
    }

    @Test
    void listMine_memberOfSameCompany_seesCompanyJobs() {
        JobManageCard card = JobManageCard.from(job(JobStatus.PUBLISHED));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.countByCompany(COMPANY_ID, null)).thenReturn(1L);
        when(jobRepository.listByCompany(COMPANY_ID, null, 10, 0L)).thenReturn(List.of(card));

        PageResult<JobManageCard> result = service.listMine(MEMBER_UID, AUTH, null, 1, 10);

        assertThat(result.items()).containsExactly(card);
        verify(jobRepository).countByCompany(COMPANY_ID, null);
    }

    @Test
    void listMine_blankStatus_noFilter() {
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(jobRepository.countByCompany(COMPANY_ID, null)).thenReturn(0L);

        PageResult<JobManageCard> result = service.listMine(UID, AUTH, "  ", 0, 0);

        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).isEmpty();
        verify(jobRepository, never()).listByCompany(anyLong(), any(), anyInt(), anyLong());
    }

    @Test
    void listMine_noCompany_returnsEmptyPageWithoutQueryingJobs() {
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        PageResult<JobManageCard> result = service.listMine(UID, AUTH, "PUBLISHED", 2, 20);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(20);
        assertThat(result.items()).isEmpty();
        verifyNoInteractions(jobRepository);
    }

    @Test
    void listMine_invalidStatus_throws10002() {
        assertThatThrownBy(() -> service.listMine(UID, AUTH, "UNKNOWN", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(companyClient, jobRepository);
    }

    @Test
    void manage_owner_returnsJobWithLatestReview() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REJECTED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        JobReview review = new JobReview(500L, JOB_ID, "HIGH", json("[]"), "摘要", "REJECT", "含违规词", 1L,
                OffsetDateTime.now());
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.of(review));

        JobDetailResponse result = service.manage(UID, AUTH, JOB_ID);

        assertThat(result.id()).isEqualTo(JOB_ID);
        assertThat(result.review()).isNotNull();
        assertThat(result.review().decision()).isEqualTo("REJECT");
        assertThat(result.review().reason()).isEqualTo("含违规词");
    }

    @Test
    void manage_memberOfSameCompany_returnsOwnerCreatedJob() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.manage(MEMBER_UID, AUTH, JOB_ID);

        assertThat(result.id()).isEqualTo(JOB_ID);
        assertThat(result.hrUserId()).isEqualTo(UID);
        assertThat(result.companyId()).isEqualTo(COMPANY_ID);
    }

    @Test
    void manage_otherCompany_throws20003() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, OTHER_COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.manage(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void manage_noCompany_throws20003() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.manage(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void manage_notFound_throws40010() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.manage(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(companyClient);
    }

    @Test
    void manage_withoutReview_returnsNullReview() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DRAFT, COMPANY_ID, null)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        JobDetailResponse result = service.manage(UID, AUTH, JOB_ID);

        assertThat(result.review()).isNull();
    }

    // ------------------------------------------------------------------ M8 渠道分发 / 向量

    @Test
    void pause_published_dispatchesOfflineAndRemovesVector() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        Job paused = job(JobStatus.PAUSED);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(paused));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        service.pause(UID, AUTH, JOB_ID);

        verify(channelDispatchService).dispatchOffline(paused);
        verify(aiVectorClient).removeJob(JOB_ID);
        verify(channelDispatchService, never()).dispatchPublish(any());
        verify(aiVectorClient, never()).embedJob(any());
    }

    @Test
    void resume_paused_dispatchesPublishAndEmbedsVector() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        Job published = job(JobStatus.PUBLISHED);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(published));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        service.resume(UID, AUTH, JOB_ID);

        verify(channelDispatchService).dispatchPublish(published);
        verify(aiVectorClient).embedJob(published);
        verify(channelDispatchService, never()).dispatchOffline(any());
        verify(aiVectorClient, never()).removeJob(anyLong());
    }

    @Test
    void offline_published_dispatchesOfflineAndRemovesVector() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));
        Job offline = job(JobStatus.OFFLINE);
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(offline));
        when(reviewRepository.findLatestByJobId(JOB_ID)).thenReturn(Optional.empty());

        service.offline(UID, AUTH, JOB_ID);

        verify(channelDispatchService).dispatchOffline(offline);
        verify(aiVectorClient).removeJob(JOB_ID);
    }

    @Test
    void pause_invalidState_doesNotDispatchOrTouchVector() {
        when(jobRepository.findByIdForUpdate(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED)));
        when(companyClient.fetchMine(AUTH)).thenReturn(Optional.of(company("APPROVED")));

        assertThatThrownBy(() -> service.pause(UID, AUTH, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40011));
        verifyNoInteractions(channelDispatchService, aiVectorClient);
    }
}
