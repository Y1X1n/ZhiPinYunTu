package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 投递详情内嵌的最新邀约摘要（M2_CONTRACTS §1.5：{@code GET /api/application/applications/{id}} →
 * {@code latestInvite}：{@code {id, status, confirmDeadline, answerDeadline, questionsReady, reportReady}}，
 * 另附 note / focus 便于招聘端展示）。
 *
 * @author zhipinyuntu
 */
public record LatestInviteSummary(
        long id,
        String status,
        OffsetDateTime confirmDeadline,
        OffsetDateTime answerDeadline,
        boolean questionsReady,
        boolean reportReady,
        String note,
        String focus) {
}
