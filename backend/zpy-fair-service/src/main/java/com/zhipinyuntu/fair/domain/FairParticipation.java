package com.zhipinyuntu.fair.domain;

import java.time.OffsetDateTime;

/**
 * 招聘会参展报名（对应 {@code fair_svc.fair_companies}）。
 *
 * @param id           报名记录 id
 * @param fairId       招聘会 id
 * @param companyId    企业 id
 * @param companyName  企业名称快照（报名时取自 company-service）
 * @param status       报名状态（PENDING / APPROVED / REJECTED）
 * @param appliedBy    报名 HR 用户 id（审核结果站内信通知对象）
 * @param reviewedBy   审核管理员 uid（可空）
 * @param rejectReason 驳回原因（可空）
 * @param createdAt    报名时间
 * @param updatedAt    更新时间
 * @author zhipinyuntu
 */
public record FairParticipation(
        long id,
        long fairId,
        long companyId,
        String companyName,
        ParticipationStatus status,
        Long appliedBy,
        Long reviewedBy,
        String rejectReason,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
