package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.DictItem;

import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 数据字典项响应（M7_CONTRACTS §2.2）。
 *
 * @param id        字典项 id
 * @param type      字典类型
 * @param typeName  类型名称
 * @param label     显示名称
 * @param sortOrder 排序值
 * @param enabled   是否启用
 * @param createdAt 创建时间（ISO-8601 带时区）
 * @param updatedAt 更新时间（ISO-8601 带时区）
 * @author zhipinyuntu
 */
public record DictItemResponse(
        long id,
        String type,
        String typeName,
        String label,
        int sortOrder,
        boolean enabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {

    public static DictItemResponse from(DictItem item, String typeName) {
        return new DictItemResponse(
                item.id(),
                item.dictType(),
                typeName,
                item.label(),
                item.sortOrder(),
                item.enabled(),
                toOffset(item.createdAt()),
                toOffset(item.updatedAt()));
    }

    private static OffsetDateTime toOffset(java.time.Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }
}
