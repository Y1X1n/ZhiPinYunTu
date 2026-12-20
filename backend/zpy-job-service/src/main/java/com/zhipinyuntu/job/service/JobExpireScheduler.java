package com.zhipinyuntu.job.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 职位到期定时任务（HR-JOB-06，M6_CONTRACTS §2）：按 {@code zpy.job.expire-cron}（默认每 30 分钟执行一次）
 * 定时调用 {@link JobExpireService#expireJobs()}；任务异常只记日志，不影响服务。
 *
 * @author zhipinyuntu
 */
@Component
public class JobExpireScheduler {

    private static final Logger log = LoggerFactory.getLogger(JobExpireScheduler.class);

    private final JobExpireService jobExpireService;

    public JobExpireScheduler(JobExpireService jobExpireService) {
        this.jobExpireService = jobExpireService;
    }

    /**
     * 定时扫描过期职位：默认每 30 分钟整点执行；异常只记日志。
     */
    @Scheduled(cron = "${zpy.job.expire-cron:0 */30 * * * *}")
    public void expireJobs() {
        try {
            JobExpireService.ExpireResult result = jobExpireService.expireJobs();
            if (result.expired() > 0) {
                log.info("职位过期定时任务完成: expired={} jobIds={}", result.expired(), result.jobIds());
            }
        } catch (Exception ex) {
            log.error("职位过期定时任务执行失败: {}", ex.getMessage(), ex);
        }
    }
}
