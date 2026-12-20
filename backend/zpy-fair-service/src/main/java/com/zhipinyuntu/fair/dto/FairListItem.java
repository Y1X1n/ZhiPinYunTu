package com.zhipinyuntu.fair.dto;

import java.time.OffsetDateTime;

/**
 * 公开招聘会列表项（GET /api/fair/fairs，M3_CONTRACTS §1）。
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
 * @param companyCount APPROVED 参展企业数
 * @author zhipinyuntu
 */
public record FairListItem(
        long id,
        String title,
        String type,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        String location,
        String onlineUrl,
        String description,
        String coverUrl,
        long companyCount) {
}
