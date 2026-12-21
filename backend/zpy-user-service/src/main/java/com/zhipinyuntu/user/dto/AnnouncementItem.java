package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.Announcement;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 管理端公告条目（M7_CONTRACTS §2.3）。
 *
 * @param id        公告 id
 * @param title     标题
 * @param content   内容
 * @param type      类型（NOTICE / BANNER）
 * @param linkUrl   跳转链接（可空）
 * @param enabled   是否发布
 * @param sortOrder 排序值
 * @param startAt   生效开始时间（可空）
 * @param endAt     生效结束时间（可空）
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @author zhipinyuntu
 */
public record AnnouncementItem(
        long id,
        String title,
        String content,
        String type,
        String linkUrl,
        boolean enabled,
        int sortOrder,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {

    public static AnnouncementItem from(Announcement announcement) {
        return new AnnouncementItem(
                announcement.id(),
                announcement.title(),
                announcement.content(),
                announcement.type(),
                announcement.linkUrl(),
                announcement.enabled(),
                announcement.sortOrder(),
                toOffset(announcement.startAt()),
                toOffset(announcement.endAt()),
                toOffset(announcement.createdAt()),
                toOffset(announcement.updatedAt()));
    }

    private static OffsetDateTime toOffset(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }
}
