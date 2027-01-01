package com.zhipinyuntu.job.service;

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
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.repository.JobReviewRepository;
import com.zhipinyuntu.job.search.JobSearchService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 管理端职位内容风控审核业务（ADM-CRC-01 ~ ADM-CRC-03，M1_CONTRACTS §4）。
 *
 * <p>审核操作仅允许 REVIEWING 状态（否则 40011）；通过 → PUBLISHED（写 ES 索引 + 清缓存 + 通知 HR），
 * 驳回 → REJECTED（写 rejectReason + 通知 HR）；违规下架 PUBLISHED/PAUSED → OFFLINE
 * （删除 ES 文档 + 清缓存 + 通知 HR）。外部副作用与站内信均在事务提交后执行。</p>
 *
 * <p>M6_CONTRACTS §3：审核通过前按 {@code job.company_id} 经 company-service 内部接口反查企业状态，
 * 企业已冻结 → 30013，不发布（管理端无企业 Authorization 头，故不走 {@code /companies/mine}）。</p>
 *
 * <p>M8_CONTRACTS §5.2 / §5.3：审核通过（进入 PUBLISHED）提交后向启用渠道推送 PUBLISH 并写入职位向量；
 * 平台违规下架（离开 PUBLISHED）提交后推送 OFFLINE 并删除职位向量；两动作均为 best-effort，不影响主流程。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class JobAuditService {

    /** 职位审核 / 下架站内信类型（M1_CONTRACTS §4）。 */
    public static final String NOTIFY_TYPE_JOB_REVIEW = "JOB_REVIEW";

    private final JobRepository jobRepository;
    private final JobReviewRepository reviewRepository;
    private final JobSearchService jobSearchService;
    private final JobCache jobCache;
    private final EventPublisher eventPublisher;
    private final ChannelDispatchService channelDispatchService;
    private final AiVectorClient aiVectorClient;
    private final CompanyClient companyClient;

    public JobAuditService(JobRepository jobRepository, JobReviewRepository reviewRepository,
                           JobSearchService jobSearchService, JobCache jobCache, EventPublisher eventPublisher,
                           ChannelDispatchService channelDispatchService, AiVectorClient aiVectorClient,
                           CompanyClient companyClient) {
        this.jobRepository = jobRepository;
        this.reviewRepository = reviewRepository;
        this.jobSearchService = jobSearchService;
        this.jobCache = jobCache;
        this.eventPublisher = eventPublisher;
        this.channelDispatchService = channelDispatchService;
        this.aiVectorClient = aiVectorClient;
        this.companyClient = companyClient;
    }

    /**
     * 审核队列分页（ADM-CRC-01）：默认 status=REVIEWING、page=1、pageSize=10；keyword 按 title / companyName 模糊；
     * 联查最新 job_reviews 返回 riskLevel / hitItems。
     */
    @Transactional(readOnly = true)
    public PageResult<ReviewQueueItem> listReviews(String statusParam, int pageParam, int pageSizeParam,
                                                   String keyword) {
        JobStatus status = (statusParam == null || statusParam.isBlank())
                ? JobStatus.REVIEWING : JobStatus.parse(statusParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        String pattern = toLikePattern(keyword);
        long total = jobRepository.countReviewQueue(status.name(), pattern);
        List<ReviewQueueItem> items = total == 0
                ? List.of()
                : jobRepository.listReviewQueue(status.name(), pattern, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 管理端职位详情（ADM-CRC-02）：完整职位 + 最新 review；不存在 → 40010。
     */
    @Transactional(readOnly = true)
    public JobDetailResponse getAdminJob(long jobId) {
        Job job = requireJob(jobId);
        return JobDetailResponse.from(job, reviewRepository.findLatestByJobId(jobId).orElse(null));
    }

    /**
     * 审核通过（ADM-CRC-03）：仅 REVIEWING（否则 40011）；企业已冻结 → 30013、不发布（M6_CONTRACTS §3，
     * 经 company-service 内部接口按 {@code company_id} 反查；company-service 不可用 → 60003，同样不发布）；
     * 回填 review(APPROVE, reviewer_id)；事务提交后写 ES 索引（refresh=wait_for）、清详情缓存、通知 HR。
     */
    @Transactional
    public JobDetailResponse approve(long adminUid, long jobId) {
        Job job = lockJob(jobId);
        if (job.status() != JobStatus.REVIEWING) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        requireCompanyNotFrozen(job.companyId());
        JobReview review = requireLatestReview(jobId);
        reviewRepository.updateDecision(review.id(), JobReview.DECISION_APPROVE, null, adminUid);
        jobRepository.updateStatus(jobId, JobStatus.PUBLISHED.name(), null);
        Job updated = requireJob(jobId);
        JobReview decided = review.withDecision(JobReview.DECISION_APPROVE, null, adminUid);
        runAfterCommit(() -> {
            jobCache.evict(jobId);
            jobSearchService.index(updated);
            channelDispatchService.dispatchPublish(updated);
            aiVectorClient.embedJob(updated);
            notifyHr(updated, "职位审核通过", "《" + updated.title() + "》已通过审核并上线");
        });
        return JobDetailResponse.from(updated, decided);
    }

    /**
     * 审核驳回（ADM-CRC-03）：reason 必填（否则 10002）；仅 REVIEWING（否则 40011）→ REJECTED + rejectReason；
     * 回填 review(REJECT, reason, reviewer_id)；事务提交后清缓存并通知 HR。
     */
    @Transactional
    public JobDetailResponse reject(long adminUid, long jobId, String reason) {
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "驳回原因不能为空");
        }
        Job job = lockJob(jobId);
        if (job.status() != JobStatus.REVIEWING) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        JobReview review = requireLatestReview(jobId);
        reviewRepository.updateDecision(review.id(), JobReview.DECISION_REJECT, trimmedReason, adminUid);
        jobRepository.updateStatus(jobId, JobStatus.REJECTED.name(), trimmedReason);
        Job updated = requireJob(jobId);
        JobReview decided = review.withDecision(JobReview.DECISION_REJECT, trimmedReason, adminUid);
        runAfterCommit(() -> {
            jobCache.evict(jobId);
            jobSearchService.delete(jobId);
            notifyHr(updated, "职位审核驳回", "《" + updated.title() + "》被驳回：" + trimmedReason);
        });
        return JobDetailResponse.from(updated, decided);
    }

    /**
     * 平台违规下架（ADM-CRC-03）：PUBLISHED / PAUSED → OFFLINE（否则 40011）；reason 选填；
     * 事务提交后删除 ES 文档、清缓存并通知 HR。
     */
    @Transactional
    public JobDetailResponse offline(long adminUid, long jobId, String reason) {
        String trimmedReason = reason == null ? null : reason.trim();
        if (trimmedReason != null && trimmedReason.isEmpty()) {
            trimmedReason = null;
        }
        final String offlineReason = trimmedReason;
        Job job = lockJob(jobId);
        if (!job.status().canOffline()) {
            throw new BizException(JobErrorCode.JOB_STATE_INVALID);
        }
        jobRepository.updateStatus(jobId, JobStatus.OFFLINE.name(), null);
        Job updated = requireJob(jobId);
        runAfterCommit(() -> {
            jobCache.evict(jobId);
            jobSearchService.delete(jobId);
            channelDispatchService.dispatchOffline(updated);
            aiVectorClient.removeJob(jobId);
            String content = "《" + updated.title() + "》已被平台下架"
                    + (offlineReason != null ? "，原因：" + offlineReason : "");
            notifyHr(updated, "职位已被平台下架", content);
        });
        return JobDetailResponse.from(updated, reviewRepository.findLatestByJobId(jobId).orElse(null));
    }

    /**
     * 向量回填重建（M8_CONTRACTS §5.3）：对全部 PUBLISHED 职位逐个写入向量，
     * 返回 {@code {total, embedded, failed}}（单条失败不中断，计入 failed）。
     */
    public ReindexResult reindexVectors() {
        List<Job> published = jobRepository.listPublished();
        if (published == null || published.isEmpty()) {
            return new ReindexResult(0, 0, 0);
        }
        int embedded = 0;
        int failed = 0;
        for (Job job : published) {
            boolean ok;
            try {
                ok = aiVectorClient.embedJob(job);
            } catch (Exception ex) {
                ok = false;
            }
            if (ok) {
                embedded++;
            } else {
                failed++;
            }
        }
        return new ReindexResult(published.size(), embedded, failed);
    }

    /**
     * 向量回填结果（M8_CONTRACTS §5.3）：{@code {total, embedded, failed}}。
     */
    public record ReindexResult(int total, int embedded, int failed) {
    }

    // ------------------------------------------------------------------ 内部工具

    private Job requireJob(long jobId) {
        return jobRepository.findById(jobId)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
    }

    private Job lockJob(long jobId) {
        return jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
    }

    private JobReview requireLatestReview(long jobId) {
        return reviewRepository.findLatestByJobId(jobId)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_REVIEW_NOT_FOUND));
    }

    /**
     * 企业冻结校验（M6_CONTRACTS §3）：按职位所属企业 id 经 company-service 内部接口反查状态
     * （管理端无企业 Authorization 头，不能走 {@code /companies/mine}）。
     *
     * <p>已冻结 → 30013；company-service 不可用 / 返回异常 → 由 {@link CompanyClient} 抛 60003。
     * 企业不存在（{@code Optional.empty()}）不视为冻结：职位创建时企业必然存在且企业不可删除，
     * 此分支仅为防御性兜底。</p>
     */
    private void requireCompanyNotFrozen(long companyId) {
        companyClient.fetchCompanyStatus(companyId)
                .filter(CompanyClient.CompanyInfo::frozen)
                .ifPresent(company -> {
                    throw new BizException(JobErrorCode.COMPANY_FROZEN);
                });
    }

    private void notifyHr(Job job, String title, String content) {
        if (job.hrUserId() == null) {
            return;
        }
        eventPublisher.notifyUser(job.hrUserId(), NOTIFY_TYPE_JOB_REVIEW, title, content);
    }

    /**
     * keyword 转 ILIKE 模糊模式（转义 % _ \，空关键字返回 null 表示不过滤）。
     */
    static String toLikePattern(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return null;
        }
        String escaped = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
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
