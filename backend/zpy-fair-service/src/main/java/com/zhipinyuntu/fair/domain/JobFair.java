package com.zhipinyuntu.fair.domain;

import java.time.OffsetDateTime;

/**
 * 招聘会（对应 {@code fair_svc.job_fairs}）。
 *
 * @param id          招聘会 id
 * @param title       标题
 * @param type        类型（CAMPUS / SOCIAL）
 * @param startAt     开始时间
 * @param endAt       结束时间
 * @param location    线下地点（可空）
 * @param onlineUrl   线上链接（可空）
 * @param description 简介（可空）
 * @param coverUrl    封面地址（可空）
 * @param status      状态（DRAFT / PUBLISHED / OFFLINE）
 * @param createdBy   创建人（管理员 uid，可空）
 * @param createdAt   创建时间
 * @param updatedAt   更新时间
 * @author zhipinyuntu
 */
public record JobFair(
        long id,
        String title,
        FairType type,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        String location,
        String onlineUrl,
        String description,
        String coverUrl,
        FairStatus status,
        Long createdBy,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
