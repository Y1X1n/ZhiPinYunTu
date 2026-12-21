package com.zhipinyuntu.job.dto;

import java.time.OffsetDateTime;

/**
 * 渠道事件（分发记录 + 回传记录合并视图，M8_CONTRACTS §5.2）。
 *
 * @param kind       {@code DELIVERY}（分发）或 {@code CALLBACK}（回传）
 * @param id         对应表主键
 * @param event      事件（PUBLISH / OFFLINE / PING 或 VIEW / APPLICATION / CLICK）
 * @param jobId      职位 id（PING 为 0）
 * @param status     分发状态（仅 DELIVERY：SUCCESS / FAILED）
 * @param httpStatus 下游 HTTP 状态码（仅 DELIVERY，异常时为空）
 * @param detail     附加信息（DELIVERY=error，CALLBACK=externalRef）
 * @param createdAt  事件时间
 * @author zhipinyuntu
 */
public record ChannelEvent(
        String kind,
        long id,
        String event,
        long jobId,
        String status,
        Integer httpStatus,
        String detail,
        OffsetDateTime createdAt) {

    public static final String KIND_DELIVERY = "DELIVERY";
    public static final String KIND_CALLBACK = "CALLBACK";
}
