package com.zhipinyuntu.application.domain;

import java.time.OffsetDateTime;

/**
 * 面试邀约（application_svc.interview_invites；M2_CONTRACTS §1.2）。
 *
 * @param id               邀约 id
 * @param applicationId    投递 id
 * @param jobId            职位 id
 * @param companyId        企业 id
 * @param seekerUserId     求职者 uid
 * @param hrUserId         HR uid（发起人 / 通知对象）
 * @param status           状态：PENDING / CONFIRMED / DECLINED / COMPLETED / EXPIRED / WITHDRAWN
 * @param note             邀约说明
 * @param focus            考察重点（传给 AI 出题）
 * @param confirmDeadline  确认截止时间
 * @param answerDeadline   作答截止时间
 * @param questionsJson    AI 出题结果 JSON 字符串（[{index,text,dimension,difficulty?}]，未就绪为空）
 * @param questionsReady   题目是否就绪
 * @param reportReady      评估报告是否已生成
 * @param createdAt        创建时间
 * @param updatedAt        更新时间
 * @author zhipinyuntu
 */
public record InterviewInvite(
        long id,
        long applicationId,
        long jobId,
        long companyId,
        long seekerUserId,
        long hrUserId,
        String status,
        String note,
        String focus,
        OffsetDateTime confirmDeadline,
        OffsetDateTime answerDeadline,
        String questionsJson,
        boolean questionsReady,
        boolean reportReady,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
