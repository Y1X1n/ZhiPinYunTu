package com.zhipinyuntu.hub.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 全局 AI 调用并发闸门（M8_CONTRACTS §8 / HUB-06）：
 *
 * <ul>
 *   <li>总并发不超过 {@code maxTotal}（{@code zpy.ai-max-concurrency}，默认 3）；</li>
 *   <li>批量匹配（低优先级，{@code MATCH_EVALUATE}）另受 {@code maxBatch}（{@code zpy.batch-max-concurrency}，默认 1）限制；</li>
 *   <li>面试类（高优先级，{@code INTERVIEW_QUESTIONS} / {@code INTERVIEW_EVALUATE}）只受总并发限制；</li>
 *   <li>释放时优先唤醒高优先级等待者：先 {@code signalAll} 高优先级条件；仅当仍有富余总槽位且批量槽位可用时
 *       才按 {@code min(availableTotal - waitingHigh, maxBatch - activeLow)} 个逐个唤醒低优先级等待者；</li>
 *   <li>等待者在超时 / 中断退出后（仍在锁内）递减等待计数并重新评估唤醒，避免空闲槽位丢失唤醒。</li>
 * </ul>
 *
 * <p>基于公平模式 {@link ReentrantLock} + 高/低两个 {@link Condition} 实现：等待者按 FIFO 重新竞争锁，
 * 高优先级等待者先被唤醒并在同一临界区内判定/占用配额。</p>
 *
 * @author zhipinyuntu
 */
public class AiQuotaGate {

    /** 获取配额的默认最长等待时间（毫秒）。 */
    public static final long DEFAULT_ACQUIRE_TIMEOUT_MS = 120_000L;

    private final int maxTotal;
    private final int maxBatch;
    private final long acquireTimeoutMs;

    private final ReentrantLock lock = new ReentrantLock(true);
    private final Condition highCondition = lock.newCondition();
    private final Condition lowCondition = lock.newCondition();

    private int activeHigh;
    private int activeLow;
    private int waitingHigh;
    private int waitingLow;

    public AiQuotaGate(int maxTotal, int maxBatch) {
        this(maxTotal, maxBatch, DEFAULT_ACQUIRE_TIMEOUT_MS);
    }

    public AiQuotaGate(int maxTotal, int maxBatch, long acquireTimeoutMs) {
        if (maxTotal <= 0) {
            throw new IllegalArgumentException("aiMaxConcurrency 必须为正整数: " + maxTotal);
        }
        if (maxBatch <= 0) {
            throw new IllegalArgumentException("batchMaxConcurrency 必须为正整数: " + maxBatch);
        }
        this.maxTotal = maxTotal;
        this.maxBatch = maxBatch;
        this.acquireTimeoutMs = acquireTimeoutMs > 0 ? acquireTimeoutMs : DEFAULT_ACQUIRE_TIMEOUT_MS;
    }

    /** 配置的获取配额默认超时（毫秒），供 Processor 调用 {@link #acquire(boolean, long)} 使用。 */
    public long acquireTimeoutMs() {
        return acquireTimeoutMs;
    }

    public int maxTotal() {
        return maxTotal;
    }

    public int maxBatch() {
        return maxBatch;
    }

    /**
     * 获取一个 AI 调用配额。
     *
     * @param highPriority true=面试类（仅受总并发限制）；false=批量匹配（另受批量并发限制）
     * @param timeoutMs    最长等待毫秒数（≤0 表示不等待，仅尝试立即获取）
     * @return 获取成功返回 true；超时或被中断返回 false
     */
    public boolean acquire(boolean highPriority, long timeoutMs) {
        long waitNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
        long deadline = System.nanoTime() + waitNanos;
        lock.lock();
        try {
            if (highPriority) {
                if (activeHigh + activeLow < maxTotal) {
                    activeHigh++;
                    return true;
                }
                if (waitNanos <= 0L) {
                    return false;
                }
                waitingHigh++;
                boolean acquired = false;
                try {
                    for (;;) {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0L) {
                            return false;
                        }
                        try {
                            highCondition.awaitNanos(remaining);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                        if (activeHigh + activeLow < maxTotal) {
                            activeHigh++;
                            acquired = true;
                            return true;
                        }
                    }
                } finally {
                    waitingHigh--;
                    if (!acquired) {
                        // 超时 / 中断退出：可能仍有空闲槽位，重新评估并通知另一优先级等待者
                        signalWaiters();
                    }
                }
            }
            if (activeHigh + activeLow < maxTotal && activeLow < maxBatch) {
                activeLow++;
                return true;
            }
            if (waitNanos <= 0L) {
                return false;
            }
            waitingLow++;
            boolean acquired = false;
            try {
                for (;;) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0L) {
                        return false;
                    }
                    try {
                        lowCondition.awaitNanos(remaining);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                    if (activeHigh + activeLow < maxTotal && activeLow < maxBatch) {
                        activeLow++;
                        acquired = true;
                        return true;
                    }
                }
            } finally {
                waitingLow--;
                if (!acquired) {
                    signalWaiters();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * 释放一个配额。参数须与获取时一致（高优先级不占批量槽位）。
     * 按优先级分别计数，某类配额空闲时重复释放会被忽略（计数钳制在 0，不产生负数，也不影响另一类配额）。
     */
    public void release(boolean highPriority) {
        lock.lock();
        try {
            if (highPriority) {
                if (activeHigh <= 0) {
                    return;
                }
                activeHigh--;
            } else {
                if (activeLow <= 0) {
                    return;
                }
                activeLow--;
            }
            signalWaiters();
        } finally {
            lock.unlock();
        }
    }

    /** 释放后按优先级唤醒等待者：高优先级优先；低优先级仅按实际可用槽位数逐个唤醒（避免惊群与抢占）。 */
    private void signalWaiters() {
        int availableTotal = maxTotal - (activeHigh + activeLow);
        if (availableTotal <= 0) {
            return;
        }
        if (waitingHigh > 0) {
            highCondition.signalAll();
            // 高优先级等待者全部拿到槽位后仍有空位，且批量槽位可用，才按剩余槽位数逐个唤醒低优先级等待者
            if (waitingLow > 0) {
                signalLow(Math.min(availableTotal - waitingHigh, maxBatch - activeLow));
            }
            return;
        }
        if (waitingLow > 0) {
            signalLow(Math.min(availableTotal, maxBatch - activeLow));
        }
    }

    private void signalLow(int count) {
        for (int i = 0; i < count; i++) {
            lowCondition.signal();
        }
    }

    /**
     * 当前配额快照：{@code {maxTotal, maxBatch, activeTotal, activeBatch, waitingHigh, waitingLow}}。
     */
    public Map<String, Object> snapshot() {
        lock.lock();
        try {
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("maxTotal", maxTotal);
            snapshot.put("maxBatch", maxBatch);
            snapshot.put("activeTotal", activeHigh + activeLow);
            snapshot.put("activeBatch", activeLow);
            snapshot.put("waitingHigh", waitingHigh);
            snapshot.put("waitingLow", waitingLow);
            return snapshot;
        } finally {
            lock.unlock();
        }
    }
}
