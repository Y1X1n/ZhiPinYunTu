package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.Announcement;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 公共生效公告条目（GET /api/user/announcements/active，M7_CONTRACTS §2.3）。
 *
 * @param id      公告 id
 * @param title   标题
 * @param content 内容
 * @param type    类型（NOTICE / BANNER）
 * @param linkUrl 跳转链接（可空）
 * @param startAt 生效开始时间（可空）
 * @param endAt   生效结束时间（可空）
 * @author zhipinyuntu
 */
public record AnnouncementActiveItem(
        long id,
        String title,
        String content,
        String type,
        String linkUrl,
        OffsetDateTime startAt,
        OffsetDateTime endAt
) {

    public static AnnouncementActiveItem from(Announcement announcement) {
        return new AnnouncementActiveItem(
                announcement.id(),
                announcement.title(),
                announcement.content(),
                announcement.type(),
                announcement.linkUrl(),
                toOffset(announcement.startAt()),
                toOffset(announcement.endAt()));
    }

    private static OffsetDateTime toOffset(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }
}
