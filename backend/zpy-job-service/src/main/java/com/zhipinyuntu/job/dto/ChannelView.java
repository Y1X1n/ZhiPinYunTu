package com.zhipinyuntu.job.dto;

import com.zhipinyuntu.job.domain.Channel;

import java.time.OffsetDateTime;

/**
 * 分发渠道视图（新建 / 编辑响应，M8_CONTRACTS §5.2）：不包含 {@code secret}。
 *
 * @param id         渠道 id
 * @param name       渠道名称
 * @param webhookUrl Webhook 地址
 * @param enabled    是否启用
 * @param createdAt  创建时间
 * @param updatedAt  更新时间
 * @author zhipinyuntu
 */
public record ChannelView(
        long id,
        String name,
        String webhookUrl,
        boolean enabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static ChannelView from(Channel channel) {
        return new ChannelView(channel.id(), channel.name(), channel.webhookUrl(), channel.enabled(),
                channel.createdAt(), channel.updatedAt());
    }
}
