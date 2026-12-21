package com.zhipinyuntu.job.domain;

import java.time.OffsetDateTime;

/**
 * 分发渠道（表 {@code job_svc.dist_channels}，M8_CONTRACTS §5.1 / CHN-01）。
 *
 * <p>{@code secret} 仅用于服务端 HMAC-SHA256 签名与回调验签，任何对外响应均不得返回。</p>
 *
 * @author zhipinyuntu
 */
public record Channel(
        long id,
        String name,
        String webhookUrl,
        String secret,
        boolean enabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
