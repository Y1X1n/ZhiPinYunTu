package com.zhipinyuntu.user.domain;

import java.time.Instant;

/**
 * 数据字典项持久化实体，对应表 {@code user_svc.sys_dict_items}（M7 ADM-SYS-01）。
 *
 * @param id        字典项 id
 * @param dictType  字典类型（job_category / industry / city / education / experience）
 * @param label     显示名称
 * @param sortOrder 排序值（升序）
 * @param enabled   是否启用
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @author zhipinyuntu
 */
public record DictItem(
        long id,
        String dictType,
        String label,
        int sortOrder,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt
) {
}
