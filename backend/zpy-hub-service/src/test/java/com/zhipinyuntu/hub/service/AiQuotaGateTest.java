package com.zhipinyuntu.hub.service;

import com.zhipinyuntu.hub.config.HubConfig;
import com.zhipinyuntu.hub.config.HubProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.fail;

/**
 * AiQuotaGate 单测（M8_CONTRACTS §8 / HUB-06）：总并发上限、批量上限、高优先级优先唤醒、超时返回 false、
 * 释放幂等与计数、快照结构与计数、非法参数、HubConfig Bean 默认配置。
 */
class AiQuotaGateTest {

    private static void awaitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("等待条件超时");
            }
            Thread.sleep(5L);
        }
    }

    @Test
    void snapshot_returnsExpectedStructureAndDefaults() {
        AiQuotaGate gate = new AiQuotaGate(3, 1);

        Map<String, Object> snapshot = gate.snapshot();

        assertThat(snapshot).containsOnlyKeys("maxTotal", "maxBatch", "activeTotal", "activeBatch",
                "waitingHigh", "waitingLow");
        assertThat(snapshot)
                .containsEntry("maxTotal", 3)
                .containsEntry("maxBatch", 1)
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);
        assertThat(gate.acquireTimeoutMs()).isEqualTo(120_000L);
    }

    @Test
    void hubConfig_buildsGateFromPropertiesDefaults() {
        HubProperties properties = new HubProperties();
        AiQuotaGate gate = new HubConfig().aiQuotaGate(properties);

        assertThat(gate.snapshot())
                .containsEntry("maxTotal", 3)
                .containsEntry("maxBatch", 1);
        assertThat(gate.acquireTimeoutMs()).isEqualTo(120_000L);

        properties.setAiMaxConcurrency(5);
        properties.setBatchMaxConcurrency(2);
        properties.setAiAcquireTimeoutMs(900L);
        AiQuotaGate custom = new HubConfig().aiQuotaGate(properties);
        assertThat(custom.snapshot())
                .containsEntry("maxTotal", 5)
                .containsEntry("maxBatch", 2);
        assertThat(custom.acquireTimeoutMs()).isEqualTo(900L);
    }

    @Test
    void invalidConstructorArguments_rejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> new AiQuotaGate(0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new AiQuotaGate(3, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new AiQuotaGate(-1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new AiQuotaGate(3, -2));
    }

    @Test
    void acquire_limitsTotalConcurrencyAcrossThreads() throws Exception {
        AiQuotaGate gate = new AiQuotaGate(2, 2);
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger current = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger acquired = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        if (gate.acquire(true, 5_000L)) {
                            acquired.incrementAndGet();
                            int now = current.incrementAndGet();
                            peak.accumulateAndGet(now, Math::max);
                            Thread.sleep(60L);
                            current.decrementAndGet();
                            gate.release(true);
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(acquired.get()).isEqualTo(threads);
        assertThat(peak.get()).isEqualTo(2);
        Map<String, Object> snapshot = gate.snapshot();
        assertThat(snapshot)
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);
    }

    @Test
    void acquire_limitsBatchConcurrencyForLowPriority() throws Exception {
        AiQuotaGate gate = new AiQuotaGate(5, 1);
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger current = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger acquired = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        if (gate.acquire(false, 5_000L)) {
                            acquired.incrementAndGet();
                            int now = current.incrementAndGet();
                            peak.accumulateAndGet(now, Math::max);
                            Thread.sleep(50L);
                            current.decrementAndGet();
                            gate.release(false);
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(acquired.get()).isEqualTo(threads);
        assertThat(peak.get()).isEqualTo(1);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0);
    }

    @Test
    void lowPriorityLimitedByBatchWhileHighPriorityOnlyLimitedByTotal() {
        AiQuotaGate gate = new AiQuotaGate(3, 1);

        assertThat(gate.acquire(false, 100L)).isTrue();
        // 批量槽位已满：低优先级等待超时，即使总并发仍有空位
        assertThat(gate.acquire(false, 30L)).isFalse();
        // 高优先级只受总并发限制，不受批量上限约束
        assertThat(gate.acquire(true, 100L)).isTrue();
        assertThat(gate.acquire(true, 100L)).isTrue();
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 3)
                .containsEntry("activeBatch", 1);
        // 总并发已满：高优先级也只能等待超时
        assertThat(gate.acquire(true, 30L)).isFalse();

        gate.release(false);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 2)
                .containsEntry("activeBatch", 0);
        gate.release(true);
        gate.release(true);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0);
    }

    @Test
    void release_wakesHighPriorityWaiterBeforeLowPriorityWaiter() throws Exception {
        AiQuotaGate gate = new AiQuotaGate(1, 1);
        assertThat(gate.acquire(false, 1_000L)).isTrue();

        AtomicReference<String> firstAcquired = new AtomicReference<>();
        CompletableFuture<Void> lowWaiter = CompletableFuture.runAsync(() -> {
            if (gate.acquire(false, 5_000L)) {
                firstAcquired.compareAndSet(null, "LOW");
                gate.release(false);
            }
        });
        // 确保低优先级先进入等待队列
        awaitUntil(() -> Integer.valueOf(1).equals(gate.snapshot().get("waitingLow")));
        CompletableFuture<Void> highWaiter = CompletableFuture.runAsync(() -> {
            if (gate.acquire(true, 5_000L)) {
                firstAcquired.compareAndSet(null, "HIGH");
                gate.release(true);
            }
        });
        awaitUntil(() -> Integer.valueOf(1).equals(gate.snapshot().get("waitingHigh")));

        gate.release(false);

        awaitUntil(() -> firstAcquired.get() != null);
        assertThat(firstAcquired.get()).isEqualTo("HIGH");
        lowWaiter.get(5, TimeUnit.SECONDS);
        highWaiter.get(5, TimeUnit.SECONDS);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);
    }

    @Test
    void acquire_timeoutReturnsFalseWithoutHoldingPermit() {
        AiQuotaGate gate = new AiQuotaGate(1, 1);
        assertThat(gate.acquire(true, 100L)).isTrue();

        long start = System.nanoTime();
        boolean acquired = gate.acquire(true, 120L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(acquired).isFalse();
        assertThat(elapsedMs).isGreaterThanOrEqualTo(100L);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 1)
                .containsEntry("waitingHigh", 0);
        // 非正超时：仅尝试立即获取
        assertThat(gate.acquire(false, 0L)).isFalse();
        assertThat(gate.acquire(false, -10L)).isFalse();
        assertThat(gate.snapshot()).containsEntry("waitingLow", 0);

        gate.release(true);
        assertThat(gate.snapshot()).containsEntry("activeTotal", 0);
        assertThat(gate.acquire(false, 0L)).isTrue();
        gate.release(false);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0);
    }

    @Test
    void release_isIdempotentAndCountsStayConsistent() {
        AiQuotaGate gate = new AiQuotaGate(2, 1);

        // 空闲时释放不产生负数
        gate.release(false);
        gate.release(true);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0);

        // 高优先级不占批量槽位
        assertThat(gate.acquire(true, 100L)).isTrue();
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 1)
                .containsEntry("activeBatch", 0);
        // 低优先级：总并发 1/2，批量 0/1 可获取
        assertThat(gate.acquire(false, 100L)).isTrue();
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 2)
                .containsEntry("activeBatch", 1);
        // 批量已满，第二个低优先级获取失败
        assertThat(gate.acquire(false, 20L)).isFalse();

        gate.release(false);
        gate.release(false);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 1)
                .containsEntry("activeBatch", 0);
        gate.release(true);
        gate.release(true);
        gate.release(false);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);
    }

    @Test
    void highWaiterTimesOut_lowWaiterAcquiresImmediatelyAfterRelease() throws Exception {
        AiQuotaGate gate = new AiQuotaGate(2, 1);
        assertThat(gate.acquire(true, 500L)).isTrue();
        assertThat(gate.acquire(false, 500L)).isTrue();

        CompletableFuture<Boolean> highWaiter = CompletableFuture.supplyAsync(() -> gate.acquire(true, 120L));
        awaitUntil(() -> Integer.valueOf(1).equals(gate.snapshot().get("waitingHigh")));
        CompletableFuture<Boolean> lowWaiter = CompletableFuture.supplyAsync(() -> gate.acquire(false, 5_000L));
        awaitUntil(() -> Integer.valueOf(1).equals(gate.snapshot().get("waitingLow")));

        // 高优先级等待者超时退出（不占用配额）
        assertThat(highWaiter.get(3, TimeUnit.SECONDS)).isFalse();
        awaitUntil(() -> Integer.valueOf(0).equals(gate.snapshot().get("waitingHigh")));

        // 释放配额后低优先级等待者应立即获得，不会因高等待者退出而丢失唤醒
        long releasedAt = System.nanoTime();
        gate.release(false);
        assertThat(lowWaiter.get(2, TimeUnit.SECONDS)).isTrue();
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - releasedAt);
        assertThat(elapsedMs).isLessThan(1_000L);

        gate.release(false);
        gate.release(true);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);
    }

    @Test
    void interruptedHighWaiter_exitsCleanlyAndNextReleaseWakesLowWaiter() throws Exception {
        AiQuotaGate gate = new AiQuotaGate(1, 1);
        assertThat(gate.acquire(true, 500L)).isTrue();

        AtomicBoolean highInterrupted = new AtomicBoolean(false);
        Thread highThread = new Thread(() -> {
            boolean acquired = gate.acquire(true, 5_000L);
            if (acquired) {
                gate.release(true);
            }
            highInterrupted.set(Thread.currentThread().isInterrupted());
        }, "high-waiter");
        highThread.start();
        awaitUntil(() -> Integer.valueOf(1).equals(gate.snapshot().get("waitingHigh")));
        CompletableFuture<Boolean> lowWaiter = CompletableFuture.supplyAsync(() -> gate.acquire(false, 5_000L));
        awaitUntil(() -> Integer.valueOf(1).equals(gate.snapshot().get("waitingLow")));

        highThread.interrupt();
        highThread.join(2_000L);
        assertThat(highThread.isAlive()).isFalse();
        assertThat(highInterrupted.get()).isTrue();
        awaitUntil(() -> Integer.valueOf(0).equals(gate.snapshot().get("waitingHigh")));

        gate.release(true);
        assertThat(lowWaiter.get(2, TimeUnit.SECONDS)).isTrue();
        gate.release(false);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);
    }

    @Test
    void batchMaxThree_lowWaitersDoNotStealSlotReleasedForHighWaiter() throws Exception {
        AiQuotaGate gate = new AiQuotaGate(2, 3);
        // 主线程持有 1 高 + 1 低：总并发已满，批量 1/3
        assertThat(gate.acquire(true, 500L)).isTrue();
        assertThat(gate.acquire(false, 500L)).isTrue();

        CountDownLatch highAcquired = new CountDownLatch(1);
        CountDownLatch allowHighRelease = new CountDownLatch(1);
        AtomicBoolean highGot = new AtomicBoolean(false);
        CompletableFuture<Void> highWaiter = CompletableFuture.runAsync(() -> {
            if (gate.acquire(true, 5_000L)) {
                highGot.set(true);
                highAcquired.countDown();
                try {
                    allowHighRelease.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                gate.release(true);
            }
        });
        awaitUntil(() -> Integer.valueOf(1).equals(gate.snapshot().get("waitingHigh")));

        int lowCount = 3;
        CountDownLatch lowAcquired = new CountDownLatch(lowCount);
        List<CompletableFuture<Void>> lowWaiters = new ArrayList<>();
        for (int i = 0; i < lowCount; i++) {
            lowWaiters.add(CompletableFuture.runAsync(() -> {
                if (gate.acquire(false, 5_000L)) {
                    lowAcquired.countDown();
                    gate.release(false);
                }
            }));
        }
        awaitUntil(() -> Integer.valueOf(lowCount).equals(gate.snapshot().get("waitingLow")));

        // 释放高优先级配额：只能唤醒高优先级等待者，低等待者不得抢走刚释放的槽位
        gate.release(true);
        assertThat(highAcquired.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(highGot.get()).isTrue();
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 2)
                .containsEntry("activeBatch", 1)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", lowCount);
        assertThat(lowAcquired.getCount()).isEqualTo(lowCount);

        // 高优先级释放后，低等待者按可用槽位逐个被唤醒并依次完成（批量槽位不超上限）
        allowHighRelease.countDown();
        assertThat(lowAcquired.await(5, TimeUnit.SECONDS)).isTrue();
        for (CompletableFuture<Void> low : lowWaiters) {
            low.get(2, TimeUnit.SECONDS);
        }
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 1)
                .containsEntry("activeBatch", 1)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);

        gate.release(false);
        assertThat(gate.snapshot())
                .containsEntry("activeTotal", 0)
                .containsEntry("activeBatch", 0)
                .containsEntry("waitingHigh", 0)
                .containsEntry("waitingLow", 0);
    }
}
