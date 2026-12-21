package com.zhipinyuntu.user.domain;

import java.time.Instant;

/**
 * 敏感词持久化实体，对应表 {@code user_svc.sys_sensitive_words}（M7 ADM-SYS-04）。
 *
 * @param id        敏感词 id
 * @param word      敏感词（唯一，大小写不敏感判重）
 * @param category  分类（默认「违禁词」）
 * @param level     风险等级：HIGH / MEDIUM / LOW
 * @param enabled   是否启用
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @author zhipinyuntu
 */
public record SensitiveWord(
        long id,
        String word,
        String category,
        String level,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt
) {
}
