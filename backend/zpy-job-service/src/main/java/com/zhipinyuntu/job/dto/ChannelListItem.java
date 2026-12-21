package com.zhipinyuntu.job.dto;

import com.zhipinyuntu.job.domain.Channel;

import java.time.OffsetDateTime;

/**
 * 管理端分发渠道列表项（M8_CONTRACTS §5.2）：渠道信息 + 统计，不包含 {@code secret}。
 *
 * @author zhipinyuntu
 */
public record ChannelListItem(
        long id,
        String name,
        String webhookUrl,
        boolean enabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        ChannelStats stats) {

    public static ChannelListItem from(Channel channel, ChannelStats stats) {
        return new ChannelListItem(channel.id(), channel.name(), channel.webhookUrl(), channel.enabled(),
                channel.createdAt(), channel.updatedAt(), stats == null ? ChannelStats.empty() : stats);
    }
}
