package com.zhipinyuntu.gateway.ratelimit;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.Collections;

/**
 * 基于 Redis 的固定窗口限流计数器（M8-5 NFR-04）。
 *
 * <p>通过 {@link ReactiveStringRedisTemplate#execute} 执行 Lua 脚本，保证 {@code INCR} 与首次
 * {@code EXPIRE} 的原子性（避免 INCR 成功但 EXPIRE 失败导致 key 永不过期）：</p>
 * <pre>
 * local current = redis.call('INCR', KEYS[1])
 * if current == 1 then
 *   redis.call('EXPIRE', KEYS[1], ARGV[1])
 * end
 * return current
 * </pre>
 *
 * <p>仅当 {@code zpy.gateway.rate-limit.enabled=true}（默认）时注册；Redis 连接由 Lettuce 懒建立，
 * Redis 未启动不影响应用启动，运行期异常由 {@code RateLimitFilter} 捕获并 fail-open 放行。</p>
 *
 * @author zhipinyuntu
 */
@Component
@ConditionalOnProperty(prefix = "zpy.gateway.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RedisRateLimitCounter implements RateLimitCounter {

    /** 固定窗口计数 Lua 脚本：原子 INCR + 首次 EXPIRE。 */
    private static final String FIXED_WINDOW_LUA =
            "local current = redis.call('INCR', KEYS[1])\n"
                    + "if current == 1 then\n"
                    + "  redis.call('EXPIRE', KEYS[1], ARGV[1])\n"
                    + "end\n"
                    + "return current";

    private static final DefaultRedisScript<Long> FIXED_WINDOW_SCRIPT =
            new DefaultRedisScript<>(FIXED_WINDOW_LUA, Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;

    public RedisRateLimitCounter(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Mono<Long> increment(String key, long windowSeconds) {
        long ttlSeconds = Math.max(1L, windowSeconds);
        return redisTemplate.execute(FIXED_WINDOW_SCRIPT, Collections.singletonList(key),
                String.valueOf(ttlSeconds)).next();
    }
}
