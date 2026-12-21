package com.zhipinyuntu.user.domain;

import java.time.Instant;

/**
 * 平台公告持久化实体，对应表 {@code user_svc.sys_announcements}（M7 ADM-SYS-02）。
 *
 * @param id        公告 id
 * @param title     标题
 * @param content   内容
 * @param type      类型：NOTICE 公告 / BANNER 横幅
 * @param linkUrl   跳转链接（可空）
 * @param enabled   是否发布（enabled=true）
 * @param sortOrder 排序值（升序）
 * @param startAt   生效开始时间（可空）
 * @param endAt     生效结束时间（可空）
 * @param createdBy 创建管理员 id（可空）
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @author zhipinyuntu
 */
public record Announcement(
        long id,
        String title,
        String content,
        String type,
        String linkUrl,
        boolean enabled,
        int sortOrder,
        Instant startAt,
        Instant endAt,
        Long createdBy,
        Instant createdAt,
        Instant updatedAt
) {
}
