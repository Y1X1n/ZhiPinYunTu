package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 发起面试邀约请求（M2_CONTRACTS §1.2 POST /api/application/applications/{id}/interview-invites）：
 * body {@code {note?, focus?, confirmDeadline?, answerDeadline?}}（ISO-8601 时间，可留空用后端默认）。
 *
 * @param note            邀约说明（可空）
 * @param focus           考察重点（可空，传给 AI 出题）
 * @param confirmDeadline 确认截止时间（默认 now+72h；须晚于当前时间）
 * @param answerDeadline  作答截止时间（默认 max(now+120h, confirmDeadline+24h)；须晚于 confirmDeadline）
 * @author zhipinyuntu
 */
public record InviteCreateRequest(
        String note,
        String focus,
        OffsetDateTime confirmDeadline,
        OffsetDateTime answerDeadline) {
}
