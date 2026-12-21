package com.zhipinyuntu.user.dto;

import java.time.OffsetDateTime;

/**
 * 新建 / 编辑公告请求（POST /api/user/admin/system/announcements 与 PUT .../{id}，M7_CONTRACTS §2.3）。
 *
 * <p>POST 时 type 缺省 NOTICE、enabled 缺省 false、sortOrder 缺省 0；PUT 为全量替换（title/content/type 必填，
 * linkUrl/startAt/endAt 传 null 表示清空，enabled/sortOrder 缺省沿用原值）。</p>
 *
 * @param title     标题（去空白 1-100）
 * @param content   内容（去空白 1-2000）
 * @param type      类型（NOTICE 公告 / BANNER 横幅）
 * @param linkUrl   跳转链接（可空，≤300，非空时须以 http://、https:// 或 / 开头）
 * @param enabled   是否发布
 * @param sortOrder 排序值
 * @param startAt   生效开始时间（可空，ISO-8601 带时区）
 * @param endAt     生效结束时间（可空，ISO-8601 带时区；与 startAt 均非空时须晚于 startAt）
 * @author zhipinyuntu
 */
public record AnnouncementRequest(
        String title,
        String content,
        String type,
        String linkUrl,
        Boolean enabled,
        Integer sortOrder,
        OffsetDateTime startAt,
        OffsetDateTime endAt
) {
}
