package com.zhipinyuntu.gateway.ratelimit;

import reactor.core.publisher.Mono;

/**
 * 网关限流计数器抽象（M8-5 NFR-04）：对固定窗口 key 原子自增并返回当前窗口计数。
 *
 * <p>生产实现为 {@link RedisRateLimitCounter}（Redis Lua 原子 INCR + 首次 EXPIRE）；
 * 单测可注入内存实现（{@code RateLimitFilterTest}），或返回 {@code Mono.error} 模拟 Redis 异常。</p>
 *
 * @author zhipinyuntu
 */
public interface RateLimitCounter {

    /**
     * 将 {@code key} 在当前固定窗口内的计数原子加一并返回加一后的值。
     *
     * @param key           限流计数键（{@code zpy:rl:{rule}:{ip}}）
     * @param windowSeconds 固定窗口长度（秒），首次计数时设置 key 过期时间
     * @return 当前窗口内的累计计数（从 1 开始）
     */
    Mono<Long> increment(String key, long windowSeconds);
}
