package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 邀约（HR 本企业视角；M2_CONTRACTS §1.2）：与求职者视角同结构 + {@code seekerName}、
 * {@code sessionProgress}（有会话时）或 null；仅当 {@code reportReady=true} 时附 {@code report}（Mongo 报告）否则 null。
 * {@code items / itemScores} 为报告就绪时附带展示的会话明细（兼容 HR 报告页逐题展示）。
 *
 * @author zhipinyuntu
 */
public record InviteHrView(
        long id,
        long applicationId,
        long jobId,
        String jobTitle,
        String companyName,
        long seekerUserId,
        String seekerName,
        String status,
        String note,
        String focus,
        OffsetDateTime confirmDeadline,
        OffsetDateTime answerDeadline,
        boolean questionsReady,
        boolean reportReady,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        SessionProgress sessionProgress,
        Map<String, Object> report,
        List<SessionItemView> items,
        List<Map<String, Object>> itemScores) {
}
