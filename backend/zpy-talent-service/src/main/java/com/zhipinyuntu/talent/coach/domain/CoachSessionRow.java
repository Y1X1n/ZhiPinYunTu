package com.zhipinyuntu.talent.coach.domain;

import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;

/**
 * PG 表 talent_svc.talent_coach_sessions 行映射（JSONB 列保留原始 JSON 字符串，序列化前显式转对象）。
 */
public record CoachSessionRow(
        Long id,
        Long companyId,
        Long interviewerUserId,
        Long orgId,
        Long scenarioId,
        Long candidateProfileId,
        String resumeSource,
        String resumeSnapshotJson,
        Long kbPackageId,
        Long ruleConfigId,
        String scenarioSnapshotJson,
        String candidatePersonaSnapshotJson,
        String mode,
        String status,
        Integer turnCount,
        String reportStatus,
        String activeReportToken,
        BigDecimal overallScore,
        String dimensionScoresJson,
        String ruleMetricsJson,
        String reportJson,
        String guardReportJson,
        String aiModel,
        String promptVersion,
        String traceId,
        String errorMessage,
        OffsetDateTime startedAt,
        OffsetDateTime completedAt,
        Long version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static final String COLUMNS = """
            id, company_id, interviewer_user_id, org_id, scenario_id, candidate_profile_id,
            resume_source, resume_snapshot, kb_package_id, rule_config_id, scenario_snapshot,
            candidate_persona_snapshot, mode, status, turn_count, report_status, active_report_token,
            overall_score, dimension_scores, rule_metrics_json, report_json, guard_report,
            ai_model, prompt_version, trace_id, error_message, started_at, completed_at, version,
            created_at, updated_at
            """;

    public static final RowMapper<CoachSessionRow> ROW_MAPPER = (rs, rowNum) -> new CoachSessionRow(
            rs.getObject("id", Long.class),
            rs.getObject("company_id", Long.class),
            rs.getObject("interviewer_user_id", Long.class),
            rs.getObject("org_id", Long.class),
            rs.getObject("scenario_id", Long.class),
            rs.getObject("candidate_profile_id", Long.class),
            rs.getString("resume_source"),
            jsonText(rs, "resume_snapshot"),
            rs.getObject("kb_package_id", Long.class),
            rs.getObject("rule_config_id", Long.class),
            jsonText(rs, "scenario_snapshot"),
            jsonText(rs, "candidate_persona_snapshot"),
            rs.getString("mode"),
            rs.getString("status"),
            rs.getObject("turn_count", Integer.class),
            rs.getString("report_status"),
            rs.getString("active_report_token"),
            rs.getBigDecimal("overall_score"),
            jsonText(rs, "dimension_scores"),
            jsonText(rs, "rule_metrics_json"),
            jsonText(rs, "report_json"),
            jsonText(rs, "guard_report"),
            rs.getString("ai_model"),
            rs.getString("prompt_version"),
            rs.getString("trace_id"),
            rs.getString("error_message"),
            rs.getObject("started_at", OffsetDateTime.class),
            rs.getObject("completed_at", OffsetDateTime.class),
            rs.getObject("version", Long.class),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static String jsonText(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        return value instanceof String s ? s : value.toString();
    }
}
