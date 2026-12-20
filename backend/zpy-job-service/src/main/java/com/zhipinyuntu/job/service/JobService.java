package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiClient;
import com.zhipinyuntu.job.client.CompanyClient;
import com.zhipinyuntu.job.domain.Job;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;

/**
 * 职位 HR 侧业务（HR-JOB-01 ~ HR-JOB-04，M1_CONTRACTS §4）。
 *
 * <p>状态机：DRAFT →(submit)→ REVIEWING →(approve)→ PUBLISHED / →(reject)→ REJECTED（可编辑后重新 submit）；
 * PUBLISHED ⇄ PAUSED；PUBLISHED / PAUSED →(offline)→ OFFLINE。所有按 id 的操作校验归属
 * （{@code job.hrUserId == uid}，否则 20003）；非法状态流转返回 40011。</p>
 *
 * <p>外部副作用（ES 同步、Redis 缓存失效）在事务提交后执行：仅 PUBLISHED 写入 ES 索引，
 * 暂停 / 下线时从 ES 删除文档并失效详情缓存，保证搜索与详情秒级反映最新状态。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);

    /** 合规检查降级时的审核摘要。 */
    static final String COMPLIANCE_DEGRADED_SUMMARY = "合规检查服务暂不可用，已转人工审核";

    private final JobRepository jobRepository;
    private final JobReviewRepository reviewRepository;
    private final CompanyClient companyClient;
    private final AiClient aiClient;
    private final JobSearchService jobSearchService;
    private final JobCache jobCache;
    private final ObjectMapper objectMapper;

    public JobService(JobRepository jobRepository, JobReviewRepository reviewRepository,
                      CompanyClient companyClient, AiClient aiClient, JobSearchService jobSearchService,
                      JobCache jobCache, ObjectMapper objectMapper) {
        this.jobRepository = jobRepository;
        this.reviewRepository = reviewRepository;
        this.companyClient = companyClient;
        this.aiClient = aiClient;
        this.jobSearchService = jobSearchService;
        this.jobCache = jobCache;
        this.objectMapper = objectMapper;
    }

    /**
     * 新建职位草稿（HR-JOB-01）：校验 HR 已有企业（company-service，无 → 40012），创建 DRAFT。
     */
    @Transactional
    public JobDetailResponse create(long uid, String authorization, CreateJobRequest request) {
        validateSalary(request.salaryMin(), request.salaryMax());
        CompanyClient.CompanyInfo company = companyClient.fetchMine(authorization)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_COMPANY_REQUIRED));
        long id = jobRepository.insert(uid, company.id(), company.name(), request.title().trim(),
                trimToNull(request.category()), request.city().trim(), trimToNull(request.workType()),
                request.salaryMin(), request.salaryMax(), Boolean.TRUE.equals(request.salaryNegotiable()),
                trimToNull(request.experience()), trimToNull(request.education()), request.headcount(),
                null, null, JobStatus.DRAFT.name(), request.deadline());
        return JobDetailResponse.from(requireJob(id), null);
    }

    /**
     * 更新职位（HR-JOB-01）：仅 DRAFT / REJECTED 可编辑（否则 40011）；归属不符 20003。
     */
    @Transactional
    public JobDetailResponse update(long uid, long id, UpdateJobRequest request) {
        validateSalary(request.salaryMin(), request.salaryMax());
        Job job = requireOwnedJobForUpdate(id, uid);
        if (!job.status().editable()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        JsonNode profile = request.profile() == null ? null : objectMapper.valueToTree(request.profile());
        int updated = jobRepository.updateDraft(id, request.title().trim(), trimToNull(request.category()),
                request.city().trim(), trimToNull(request.workType()), request.salaryMin(), request.salaryMax(),
                Boolean.TRUE.equals(request.salaryNegotiable()), trimToNull(request.experience()),
                trimToNull(request.education()), request.headcount(), trimToNull(request.description()),
                profile, request.deadline());
        if (updated == 0) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobCache.evict(id);
        return JobDetailResponse.from(requireJob(id), reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * AI 生成职位描述与岗位画像（HR-JOB-02）：调 AI-JOB-01，成功后写入职位 description / profile 并返回。
     * 仅 DRAFT / REJECTED 可生成（否则 40011）；AI 失败 → 40013。
     */
    public GenerateResponse generate(long uid, String authorization, long id) {
        Job job = requireOwnedJob(id, uid);
        if (!job.status().editable()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        // 行业上下文来自 company-service（best-effort：不可用时降级为职位已存的企业名称）
        String companyName = job.companyName();
        String companyIndustry = null;
        try {
            Optional<CompanyClient.CompanyInfo> company = companyClient.fetchMine(authorization);
            if (company.isPresent()) {
                if (company.get().name() != null) {
                    companyName = company.get().name();
                }
                companyIndustry = company.get().industry();
            }
        } catch (RuntimeException ex) {
            log.warn("生成职位时获取企业信息失败，降级使用职位快照企业名 jobId={}: {}", id, ex.toString());
        }
        AiClient.JobGenerateResult result = aiClient.generate(new AiClient.GeneratePrompt(
                job.title(), job.category(), job.city(), job.workType(), job.salaryMin(), job.salaryMax(),
                job.experience(), job.education(), job.headcount(), companyName, companyIndustry));
        int updated = jobRepository.updateGenerated(id, result.description(), result.profile());
        if (updated == 0) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobCache.evict(id);
        return new GenerateResponse(result.description(), result.profile());
    }

    /**
     * 提交发布（HR-JOB-03）：仅 DRAFT / REJECTED（否则 40011）；公司需 APPROVED（无公司 40012，未认证 30001）；
     * description 非空（否则 10002）；调 AI-CRC-01 写 job_reviews（decision 空）→ REVIEWING。
     *
     * <p>AI 合规检查失败时降级：riskLevel=null、hitItems=[]、summary 标注降级，仍进入人工审核队列。</p>
     */
    @Transactional
    public JobDetailResponse submit(long uid, String authorization, long id) {
        Job job = requireOwnedJobForUpdate(id, uid);
        if (!job.status().editable()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        CompanyClient.CompanyInfo company = companyClient.fetchMine(authorization)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_COMPANY_REQUIRED));
        if (!"APPROVED".equals(company.certStatus())) {
            throw new BizException(CommonErrorCode.COMPANY_NOT_VERIFIED);
        }
        String description = job.description() == null ? "" : job.description().trim();
        if (description.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "职位描述不能为空，请先补全职位描述");
        }
        Optional<AiClient.ComplianceResult> compliance =
                aiClient.checkCompliance(job.title(), description, job.companyName());
        String riskLevel;
        JsonNode hitItems;
        String summary;
        if (compliance.isPresent()) {
            riskLevel = compliance.get().riskLevel();
            hitItems = compliance.get().hitItems();
            summary = compliance.get().summary();
        } else {
            riskLevel = null;
            hitItems = objectMapper.createArrayNode();
            summary = COMPLIANCE_DEGRADED_SUMMARY;
        }
        jobRepository.updateStatus(id, JobStatus.REVIEWING.name(), null);
        long reviewId = reviewRepository.insert(id, riskLevel, hitItems, summary);
        JobReview review = new JobReview(reviewId, id, riskLevel, hitItems, summary, null, null, null, null);
        Job updated = requireJob(id);
        return JobDetailResponse.from(updated, review);
    }

    /**
     * 暂停招聘（HR-JOB-04）：PUBLISHED → PAUSED（否则 40011）；事务提交后删除 ES 文档并失效详情缓存。
     */
    @Transactional
    public JobDetailResponse pause(long uid, long id) {
        Job job = requireOwnedJobForUpdate(id, uid);
        if (!job.status().canPause()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobRepository.updateStatus(id, JobStatus.PAUSED.name(), null);
        Job updated = requireJob(id);
        runAfterCommit(() -> {
            jobCache.evict(id);
            jobSearchService.delete(id);
        });
        return JobDetailResponse.from(updated, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * 恢复招聘（HR-JOB-04）：PAUSED → PUBLISHED（否则 40011）；事务提交后失效缓存并写 ES 索引。
     */
    @Transactional
    public JobDetailResponse resume(long uid, long id) {
        Job job = requireOwnedJobForUpdate(id, uid);
        if (!job.status().canResume()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobRepository.updateStatus(id, JobStatus.PUBLISHED.name(), null);
        Job updated = requireJob(id);
        runAfterCommit(() -> {
            jobCache.evict(id);
            jobSearchService.index(updated);
        });
        return JobDetailResponse.from(updated, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * HR 下线职位（HR-JOB-04）：PUBLISHED / PAUSED → OFFLINE（否则 40011）；删除 ES 文档并失效缓存。
     */
    @Transactional
    public JobDetailResponse offline(long uid, long id) {
        Job job = requireOwnedJobForUpdate(id, uid);
        if (!job.status().canOffline()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobRepository.updateStatus(id, JobStatus.OFFLINE.name(), null);
        Job updated = requireJob(id);
        runAfterCommit(() -> {
            jobCache.evict(id);
            jobSearchService.delete(id);
        });
        return JobDetailResponse.from(updated, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    /**
     * 本 HR 发布的职位分页（HR-JOB-04）：可按状态筛选。
     */
    @Transactional(readOnly = true)
    public PageResult<JobManageCard> listMine(long uid, String statusParam, int pageParam, int pageSizeParam) {
        String status = (statusParam == null || statusParam.isBlank()) ? null : JobStatus.parse(statusParam).name();
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        long total = jobRepository.countByHr(uid, status);
        List<JobManageCard> items = total == 0
                ? List.of()
                : jobRepository.listByHr(uid, status, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 本人职位详情（HR-JOB-04）：含 description / profile / 最新 review；归属不符 20003。
     */
    @Transactional(readOnly = true)
    public JobDetailResponse manage(long uid, long id) {
        Job job = requireOwnedJob(id, uid);
        return JobDetailResponse.from(job, reviewRepository.findLatestByJobId(id).orElse(null));
    }

    // ------------------------------------------------------------------ 内部工具

    private Job requireJob(long id) {
        return jobRepository.findById(id)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
    }

    private Job requireOwnedJob(long id, long uid) {
        Job job = requireJob(id);
        checkOwner(job, uid);
        return job;
    }

    private Job requireOwnedJobForUpdate(long id, long uid) {
        Job job = jobRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
        checkOwner(job, uid);
        return job;
    }

    private static void checkOwner(Job job, long uid) {
        if (job.hrUserId() == null || job.hrUserId() != uid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
    }

    private static void validateSalary(Integer salaryMin, Integer salaryMax) {
        if (salaryMin != null && salaryMax != null && salaryMin > salaryMax) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "薪资下限不能大于薪资上限");
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 事务提交后执行（避免事务回滚仍产生外部副作用）；无事务上下文时立即执行。
     */
    private static void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
