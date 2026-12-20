package com.zhipinyuntu.job.service;

import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.search.JobSearchService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 职位到期自动过期业务（HR-JOB-06，M6_CONTRACTS §2）。
 *
 * <p>过期条件：{@code status='PUBLISHED' AND deadline IS NOT NULL AND deadline < CURRENT_DATE}；
 * 处理：批量置 {@code EXPIRED}（updated_at=now）→ 从 ES 移除（复用 {@link JobSearchService#delete(long)}，
 * refresh=wait_for）→ 删除 Redis 详情缓存 {@code zpy:job:detail:{id}}；返回 {@code {expired, jobIds}}。</p>
 *
 * <p>定时触发见 {@link JobExpireScheduler}（默认每 30 分钟，cron 可用 {@code zpy.job.expire-cron} 覆盖）；
 * 管理端手动触发见 {@code POST /api/job/admin/jobs/expire-scan}。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class JobExpireService {

    private final JobRepository jobRepository;
    private final JobSearchService jobSearchService;
    private final JobCache jobCache;

    public JobExpireService(JobRepository jobRepository, JobSearchService jobSearchService, JobCache jobCache) {
        this.jobRepository = jobRepository;
        this.jobSearchService = jobSearchService;
        this.jobCache = jobCache;
    }

    /**
     * 执行一次过期扫描：置 EXPIRED → 事务提交后清理 ES 文档与 Redis 详情缓存；返回 {@code {expired, jobIds}}。
     */
    @Transactional
    public ExpireResult expireJobs() {
        List<Long> jobIds = jobRepository.expireOverdueJobs();
        if (!jobIds.isEmpty()) {
            runAfterCommit(() -> {
                for (Long jobId : jobIds) {
                    jobCache.evict(jobId);
                    jobSearchService.delete(jobId);
                }
            });
        }
        return new ExpireResult(jobIds.size(), jobIds);
    }

    /**
     * 事务提交后执行（避免事务回滚仍清理 ES / Redis）；无事务上下文时立即执行。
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

    /**
     * 过期扫描结果（M6_CONTRACTS §2）：{@code expired} 本次过期数量，{@code jobIds} 过期职位 id 列表。
     */
    public record ExpireResult(int expired, List<Long> jobIds) {
    }
}
