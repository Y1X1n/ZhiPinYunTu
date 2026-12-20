package com.zhipinyuntu.application.domain;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Offer（application_svc.offers；M2_CONTRACTS §1.4）。
 *
 * @param id             Offer id
 * @param applicationId  投递 id（唯一）
 * @param companyId      企业 id
 * @param seekerUserId   求职者 uid
 * @param hrUserId       发放 HR uid
 * @param jobTitle       投递时固化的职位名称
 * @param position       发放岗位
 * @param salaryDetail   薪资说明
 * @param onboardDate    入职日期（可空）
 * @param workLocation   工作地点（可空）
 * @param validUntil     有效期截止时间
 * @param remark         备注
 * @param status         状态：SENT / ACCEPTED / DECLINED / EXPIRED
 * @param sentAt         发放时间
 * @param respondedAt    候选人回应时间（未回应为空）
 * @param createdAt      创建时间
 * @param updatedAt      更新时间
 * @author zhipinyuntu
 */
public record Offer(
        long id,
        long applicationId,
        long companyId,
        long seekerUserId,
        long hrUserId,
        String jobTitle,
        String position,
        String salaryDetail,
        LocalDate onboardDate,
        String workLocation,
        OffsetDateTime validUntil,
        String remark,
        String status,
        OffsetDateTime sentAt,
        OffsetDateTime respondedAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
