package com.zhipinyuntu.fair.dto;

import java.time.OffsetDateTime;

/**
 * 本企业招聘会报名记录（GET /api/fair/my-fairs 列表项，M3_CONTRACTS §1）。
 *
 * @param fairId              招聘会 id
 * @param title               招聘会标题
 * @param type                招聘会类型
 * @param startAt             开始时间
 * @param endAt               结束时间
 * @param location            线下地点
 * @param onlineUrl           线上链接
 * @param fairStatus          招聘会状态（DRAFT / PUBLISHED / OFFLINE）
 * @param participationStatus 本企业报名状态（PENDING / APPROVED / REJECTED）
 * @param rejectReason        驳回原因（可空）
 * @author zhipinyuntu
 */
public record MyFairItem(
        long fairId,
        String title,
        String type,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        String location,
        String onlineUrl,
        String fairStatus,
        String participationStatus,
        String rejectReason) {
}
