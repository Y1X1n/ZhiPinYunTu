package com.zhipinyuntu.fair.dto;

import java.time.OffsetDateTime;

/**
 * 管理端招聘会对象（GET /api/fair/admin/fairs 列表项；POST / PUT / publish / offline 返回，M3_CONTRACTS §1）。
 *
 * @param id           招聘会 id
 * @param title        标题
 * @param type         类型（CAMPUS / SOCIAL）
 * @param startAt      开始时间
 * @param endAt        结束时间
 * @param location     线下地点
 * @param onlineUrl    线上链接
 * @param description  简介
 * @param coverUrl     封面地址
 * @param status       状态（DRAFT / PUBLISHED / OFFLINE）
 * @param companyCount APPROVED 参展企业数
 * @param pendingCount 待审核参展报名数
 * @param createdAt    创建时间
 * @param updatedAt    更新时间
 * @author zhipinyuntu
 */
public record FairAdminResponse(
        long id,
        String title,
        String type,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        String location,
        String onlineUrl,
        String description,
        String coverUrl,
        String status,
        long companyCount,
        long pendingCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
