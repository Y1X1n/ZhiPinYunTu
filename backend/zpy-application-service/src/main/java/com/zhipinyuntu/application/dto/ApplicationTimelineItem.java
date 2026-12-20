package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 投递时间线条目（M1_CONTRACTS §6：{@code {fromStatus,toStatus,operatorType,remark,createdAt}}）。
 *
 * @author zhipinyuntu
 */
public record ApplicationTimelineItem(
        String fromStatus,
        String toStatus,
        String operatorType,
        String remark,
        OffsetDateTime createdAt) {
}
