package com.zhipinyuntu.fair.dto;

import java.time.OffsetDateTime;

/**
 * 管理端参展报名审核列表项（GET /api/fair/admin/participations，M3_CONTRACTS §1）。
 *
 * @param id           报名记录 id
 * @param fairId       招聘会 id
 * @param fairTitle    招聘会标题
 * @param companyId    企业 id
 * @param companyName  企业名称
 * @param status       报名状态（PENDING / APPROVED / REJECTED）
 * @param rejectReason 驳回原因（可空）
 * @param createdAt    报名时间
 * @author zhipinyuntu
 */
public record AdminParticipationItem(
        long id,
        long fairId,
        String fairTitle,
        long companyId,
        String companyName,
        String status,
        String rejectReason,
        OffsetDateTime createdAt) {
}
