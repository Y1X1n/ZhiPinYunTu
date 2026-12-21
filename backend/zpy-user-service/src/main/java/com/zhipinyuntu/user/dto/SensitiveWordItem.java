package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.SensitiveWord;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 敏感词条目（M7_CONTRACTS §2.4）。
 *
 * @param id        敏感词 id
 * @param word      敏感词
 * @param category  分类
 * @param level     风险等级（HIGH / MEDIUM / LOW）
 * @param enabled   是否启用
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @author zhipinyuntu
 */
public record SensitiveWordItem(
        long id,
        String word,
        String category,
        String level,
        boolean enabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {

    public static SensitiveWordItem from(SensitiveWord sensitiveWord) {
        return new SensitiveWordItem(
                sensitiveWord.id(),
                sensitiveWord.word(),
                sensitiveWord.category(),
                sensitiveWord.level(),
                sensitiveWord.enabled(),
                toOffset(sensitiveWord.createdAt()),
                toOffset(sensitiveWord.updatedAt()));
    }

    private static OffsetDateTime toOffset(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }
}
