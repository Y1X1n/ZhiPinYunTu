package com.zhipinyuntu.job.service;

import com.zhipinyuntu.job.client.AiVectorClient;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 职位向量异步清理（M8_CONTRACTS §5.3）：把 {@link AiVectorClient#removeJob(long)} 投递到有界单线程队列执行。
 *
 * <p>过期扫描等批量场景若逐条同步 HTTP（连接 1s / 读取 8s）会阻塞事务提交后的清理流程，故改为异步投递：
 * 单线程 + 有界队列（{@value #QUEUE_CAPACITY}），队列满 / 线程池已关闭时丢弃任务并记日志；任何异常吞掉记日志，
 * 不影响主流程（向量删除与既有调用点一致，均为 best-effort）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class VectorSyncService {

    private static final Logger log = LoggerFactory.getLogger(VectorSyncService.class);

    /** 待删除队列容量（有界，避免积压无上限）。 */
    static final int QUEUE_CAPACITY = 256;

    private final AiVectorClient aiVectorClient;
    private final ExecutorService executor;

    public VectorSyncService(AiVectorClient aiVectorClient) {
        this.aiVectorClient = aiVectorClient;
        AtomicInteger threadIndex = new AtomicInteger(1);
        this.executor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "zpy-vector-sync-" + threadIndex.getAndIncrement());
                    thread.setDaemon(true);
                    return thread;
                },
                (runnable, pool) -> log.warn("职位向量删除队列已满（容量 {}），丢弃任务", QUEUE_CAPACITY));
    }

    /**
     * 异步删除职位向量（best-effort）：提交到单线程有界队列；提交失败 / 执行异常只记日志。
     *
     * @param jobId 职位 id（null 时忽略）
     */
    public void removeAsync(Long jobId) {
        if (jobId == null) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    aiVectorClient.removeJob(jobId);
                } catch (Exception ex) {
                    log.warn("异步删除职位向量失败（忽略）jobId={}: {}", jobId, ex.toString());
                }
            });
        } catch (Exception ex) {
            log.warn("提交职位向量删除任务失败（忽略）jobId={}: {}", jobId, ex.toString());
        }
    }

    /**
     * 应用关闭时停止接收新任务并等待在途任务（最多 2s），超时强制中断。
     */
    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
