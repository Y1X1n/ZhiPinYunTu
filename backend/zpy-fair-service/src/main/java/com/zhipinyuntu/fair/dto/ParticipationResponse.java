package com.zhipinyuntu.fair.dto;

import com.zhipinyuntu.fair.domain.FairParticipation;

import java.time.OffsetDateTime;

/**
 * 参展报名记录（POST /api/fair/fairs/{id}/apply 返回，M3_CONTRACTS §1）。
 *
 * @param id           报名记录 id
 * @param fairId       招聘会 id
 * @param companyId    企业 id
 * @param companyName  企业名称
 * @param status       报名状态（PENDING / APPROVED / REJECTED）
 * @param rejectReason 驳回原因（可空）
 * @param createdAt    报名时间
 * @author zhipinyuntu
 */
public record ParticipationResponse(
        long id,
        long fairId,
        long companyId,
        String companyName,
        String status,
        String rejectReason,
        OffsetDateTime createdAt) {

    public static ParticipationResponse from(FairParticipation participation) {
        return new ParticipationResponse(
                participation.id(),
                participation.fairId(),
                participation.companyId(),
                participation.companyName(),
                participation.status().name(),
                participation.rejectReason(),
                participation.createdAt());
    }
}
