package com.zhipinyuntu.talent.coach.repository;

import com.zhipinyuntu.talent.coach.JsonSupport;
import com.zhipinyuntu.talent.coach.domain.CoachSessionRow;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * COACH 子域 PostgreSQL 仓储（表 10–13 归属 COACH 写入；KB/规则/岗位/知识包仅只读 SELECT）。
 *
 * <p>所有 SQL 显式带 talent_svc. 前缀并参数化；所有 JSONB 列写入使用 CAST(:p AS jsonb)。</p>
 */
@Repository
public class CoachJdbcRepository {

    private final JdbcClient jdbcClient;

    public CoachJdbcRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    // ------------------------------------------------------------------
    // 场景与候选人模板
    // ------------------------------------------------------------------

    public List<Map<String, Object>> findEnabledScenarios(long companyId, String jobFamily) {
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM talent_svc.talent_coach_scenarios WHERE company_id = :companyId AND enabled = TRUE");
        if (jobFamily != null && !jobFamily.isBlank()) {
            sql.append(" AND job_family = :jobFamily");
        }
        sql.append(" ORDER BY id ASC");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString()).param("companyId", companyId);
        if (jobFamily != null && !jobFamily.isBlank()) {
            spec = spec.param("jobFamily", jobFamily.trim());
        }
        return spec.query(scenarioMapper()).list();
    }

    public Map<String, Object> findScenario(long companyId, long scenarioId) {
        return jdbcClient.sql("SELECT * FROM talent_svc.talent_coach_scenarios WHERE company_id = :companyId AND id = :id")
                .param("companyId", companyId)
                .param("id", scenarioId)
                .query(scenarioMapper())
                .optional()
                .orElse(null);
    }

    public List<Map<String, Object>> findCandidates(long companyId, String jobFamily) {
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM talent_svc.talent_coach_candidates WHERE company_id = :companyId");
        if (jobFamily != null && !jobFamily.isBlank()) {
            sql.append(" AND job_family = :jobFamily");
        }
        sql.append(" ORDER BY id ASC");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString()).param("companyId", companyId);
        if (jobFamily != null && !jobFamily.isBlank()) {
            spec = spec.param("jobFamily", jobFamily.trim());
        }
        return spec.query(candidateMapper()).list();
    }

    public Map<String, Object> findCandidate(long companyId, long candidateId) {
        return jdbcClient.sql("SELECT * FROM talent_svc.talent_coach_candidates WHERE company_id = :companyId AND id = :id")
                .param("companyId", companyId)
                .param("id", candidateId)
                .query(candidateMapper())
                .optional()
                .orElse(null);
    }

    public long insertCandidate(long companyId, String code, String label, String jobFamily, Long positionId,
                                Map<String, Object> resumeSnapshot, List<Map<String, Object>> publicFacts,
                                List<Map<String, Object>> hiddenLayers, List<Map<String, Object>> attractionConcerns,
                                Long kbPackageId, long createdBy) {
        return jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_coach_candidates
                        (company_id, code, label, job_family, position_id, resume_snapshot, public_facts, hidden_layers,
                         attraction_concerns, kb_package_id, created_by)
                        VALUES (:companyId, :code, :label, :jobFamily, :positionId,
                                CAST(:resumeSnapshot AS jsonb), CAST(:publicFacts AS jsonb), CAST(:hiddenLayers AS jsonb),
                                CAST(:attractionConcerns AS jsonb), :kbPackageId, :createdBy)
                        RETURNING id
                        """)
                .param("companyId", companyId)
                .param("code", code)
                .param("label", label)
                .param("jobFamily", jobFamily)
                .param("positionId", positionId)
                .param("resumeSnapshot", JsonSupport.toJson(resumeSnapshot))
                .param("publicFacts", JsonSupport.toJson(publicFacts))
                .param("hiddenLayers", JsonSupport.toJson(hiddenLayers))
                .param("attractionConcerns", JsonSupport.toJson(attractionConcerns))
                .param("kbPackageId", kbPackageId)
                .param("createdBy", createdBy)
                .query(Long.class)
                .single();
    }

    // ------------------------------------------------------------------
    // 会话（表 11）
    // ------------------------------------------------------------------

    public void acquireSessionRequestLock(String lockKey) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtext(:lockKey))")
                .param("lockKey", lockKey)
                .query((rs, rowNum) -> 0)
                .single();
    }

    public CoachSessionRow findSessionByClientRequestKey(long companyId, long userId, String clientRequestKey) {
        return jdbcClient.sql("""
                        SELECT * FROM talent_svc.talent_coach_sessions
                        WHERE company_id = :companyId AND interviewer_user_id = :userId
                          AND scenario_snapshot ->> 'clientRequestKey' = :clientRequestKey
                        ORDER BY id DESC LIMIT 1
                        """)
                .param("companyId", companyId)
                .param("userId", userId)
                .param("clientRequestKey", clientRequestKey)
                .query(CoachSessionRow.ROW_MAPPER)
                .optional()
                .orElse(null);
    }

    public CoachSessionRow insertSession(long companyId, long interviewerUserId, Long orgId, long scenarioId,
                                         Long candidateProfileId, String resumeSource,
                                         Map<String, Object> resumeSnapshot, long kbPackageId, long ruleConfigId,
                                         Map<String, Object> scenarioSnapshot,
                                         Map<String, Object> candidatePersonaSnapshot,
                                         String mode, int maxTurns, String traceId) {
        return jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_coach_sessions
                        (company_id, interviewer_user_id, org_id, scenario_id, candidate_profile_id, resume_source,
                         resume_snapshot, kb_package_id, rule_config_id, scenario_snapshot, candidate_persona_snapshot,
                         mode, status, turn_count, report_status, trace_id)
                        VALUES (:companyId, :interviewerUserId, :orgId, :scenarioId, :candidateProfileId, :resumeSource,
                                CAST(:resumeSnapshot AS jsonb), :kbPackageId, :ruleConfigId,
                                CAST(:scenarioSnapshot AS jsonb), CAST(:candidatePersonaSnapshot AS jsonb),
                                :mode, 'READY', 0, 'NONE', :traceId)
                        RETURNING *
                        """)
                .param("companyId", companyId)
                .param("interviewerUserId", interviewerUserId)
                .param("orgId", orgId)
                .param("scenarioId", scenarioId)
                .param("candidateProfileId", candidateProfileId)
                .param("resumeSource", resumeSource)
                .param("resumeSnapshot", JsonSupport.toJson(resumeSnapshot))
                .param("kbPackageId", kbPackageId)
                .param("ruleConfigId", ruleConfigId)
                .param("scenarioSnapshot", JsonSupport.toJson(scenarioSnapshot))
                .param("candidatePersonaSnapshot", JsonSupport.toJson(candidatePersonaSnapshot))
                .param("mode", mode)
                .param("traceId", traceId)
                .query(CoachSessionRow.ROW_MAPPER)
                .single();
    }

    public CoachSessionRow findSession(long companyId, long id) {
        return jdbcClient.sql("SELECT * FROM talent_svc.talent_coach_sessions WHERE company_id = :companyId AND id = :id")
                .param("companyId", companyId)
                .param("id", id)
                .query(CoachSessionRow.ROW_MAPPER)
                .optional()
                .orElse(null);
    }

    public CoachSessionRow findSessionGlobal(long id) {
        return jdbcClient.sql("SELECT * FROM talent_svc.talent_coach_sessions WHERE id = :id")
                .param("id", id)
                .query(CoachSessionRow.ROW_MAPPER)
                .optional()
                .orElse(null);
    }

    private String sessionFilterWhere(boolean scopeAll, boolean allCompanyScope, String status) {
        StringBuilder where = new StringBuilder(" WHERE company_id = :companyId");
        if (scopeAll) {
            if (!allCompanyScope) {
                where.append(" AND org_id IN (:orgIds)");
            }
        } else {
            where.append(" AND interviewer_user_id = :userId");
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status = :status");
        }
        return where.toString();
    }

    private JdbcClient.StatementSpec bindSessionFilter(JdbcClient.StatementSpec spec, long companyId,
                                                       boolean scopeAll, boolean allCompanyScope,
                                                       List<Long> orgIds, long userId, String status) {
        spec = spec.param("companyId", companyId);
        if (scopeAll && !allCompanyScope) {
            spec = spec.param("orgIds", orgIds);
        }
        if (!scopeAll) {
            spec = spec.param("userId", userId);
        }
        if (status != null && !status.isBlank()) {
            spec = spec.param("status", status.trim());
        }
        return spec;
    }

    public long countSessions(long companyId, boolean scopeAll, boolean allCompanyScope, List<Long> orgIds,
                              long userId, String status) {
        if (scopeAll && !allCompanyScope && (orgIds == null || orgIds.isEmpty())) {
            return 0L;
        }
        String where = sessionFilterWhere(scopeAll, allCompanyScope, status);
        JdbcClient.StatementSpec spec = bindSessionFilter(
                jdbcClient.sql("SELECT COUNT(*) FROM talent_svc.talent_coach_sessions" + where),
                companyId, scopeAll, allCompanyScope, orgIds, userId, status);
        Long total = spec.query(Long.class).single();
        return total == null ? 0L : total;
    }

    public List<CoachSessionRow> findSessions(long companyId, boolean scopeAll, boolean allCompanyScope,
                                              List<Long> orgIds, long userId, String status, int page, int pageSize) {
        if (scopeAll && !allCompanyScope && (orgIds == null || orgIds.isEmpty())) {
            return List.of();
        }
        String where = sessionFilterWhere(scopeAll, allCompanyScope, status);
        String sql = "SELECT * FROM talent_svc.talent_coach_sessions" + where
                + " ORDER BY id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = bindSessionFilter(jdbcClient.sql(sql),
                companyId, scopeAll, allCompanyScope, orgIds, userId, status)
                .param("limit", pageSize)
                .param("offset", (long) (page - 1) * pageSize);
        return spec.query(CoachSessionRow.ROW_MAPPER).list();
    }

    public int casStartSession(long id, long expectedVersion) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_coach_sessions
                        SET status = 'IN_PROGRESS', started_at = COALESCE(started_at, now()),
                            version = version + 1, updated_at = now()
                        WHERE id = :id AND status = 'READY' AND version = :expectedVersion
                        """)
                .param("id", id)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public int casApplyTurn(long id, int expectedTurnCount, long expectedVersion, boolean reachedMax,
                            String reportToken, String ruleMetricsJson) {
        String targetStatus = reachedMax ? "GENERATING_REPORT" : "IN_PROGRESS";
        StringBuilder sql = new StringBuilder("""
                UPDATE talent_svc.talent_coach_sessions
                SET turn_count = turn_count + 1, status = :targetStatus,
                    started_at = COALESCE(started_at, now()),
                    rule_metrics_json = CAST(:ruleMetrics AS jsonb),
                    version = version + 1, updated_at = now()
                """);
        if (reachedMax) {
            sql.append(", report_status = 'PENDING', active_report_token = :reportToken, error_message = NULL");
        }
        sql.append(" WHERE id = :id AND turn_count = :expectedTurnCount AND version = :expectedVersion")
                .append(" AND status IN ('READY','IN_PROGRESS')");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString())
                .param("targetStatus", targetStatus)
                .param("ruleMetrics", ruleMetricsJson)
                .param("id", id)
                .param("expectedTurnCount", expectedTurnCount)
                .param("expectedVersion", expectedVersion);
        if (reachedMax) {
            spec = spec.param("reportToken", reportToken);
        }
        return spec.update();
    }

    public int casBeginReport(long id, Long expectedVersion, String reportToken) {
        StringBuilder sql = new StringBuilder("""
                UPDATE talent_svc.talent_coach_sessions
                SET status = 'GENERATING_REPORT', report_status = 'PENDING', active_report_token = :reportToken,
                    error_message = NULL, overall_score = NULL, dimension_scores = NULL, report_json = NULL,
                    guard_report = NULL, version = version + 1, updated_at = now()
                WHERE id = :id AND status IN ('READY','IN_PROGRESS') AND turn_count >= 2
                """);
        if (expectedVersion != null) {
            sql.append(" AND version = :expectedVersion");
        }
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString())
                .param("id", id)
                .param("reportToken", reportToken);
        if (expectedVersion != null) {
            spec = spec.param("expectedVersion", expectedVersion);
        }
        return spec.update();
    }

    public int casRetryReport(long id, String reportToken) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_coach_sessions
                        SET status = 'GENERATING_REPORT', report_status = 'PENDING', active_report_token = :reportToken,
                            error_message = NULL, overall_score = NULL, dimension_scores = NULL, report_json = NULL,
                            guard_report = NULL, completed_at = NULL, version = version + 1, updated_at = now()
                        WHERE id = :id AND status = 'REPORT_FAILED'
                        """)
                .param("id", id)
                .param("reportToken", reportToken)
                .update();
    }

    public int casResumeReport(long id, Long expectedVersion) {
        StringBuilder sql = new StringBuilder("""
                UPDATE talent_svc.talent_coach_sessions
                SET status = 'IN_PROGRESS', report_status = 'NONE', active_report_token = NULL,
                    error_message = NULL, version = version + 1, updated_at = now()
                WHERE id = :id AND status = 'REPORT_FAILED'
                """);
        if (expectedVersion != null) {
            sql.append(" AND version = :expectedVersion");
        }
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString()).param("id", id);
        if (expectedVersion != null) {
            spec = spec.param("expectedVersion", expectedVersion);
        }
        return spec.update();
    }

    public int casAbort(long id, Long expectedVersion) {
        StringBuilder sql = new StringBuilder("""
                UPDATE talent_svc.talent_coach_sessions
                SET status = 'ABORTED',
                    report_status = CASE WHEN report_status = 'DONE' THEN 'DONE' ELSE 'NONE' END,
                    active_report_token = NULL, version = version + 1, updated_at = now()
                WHERE id = :id AND status NOT IN ('COMPLETED','ABORTED')
                """);
        if (expectedVersion != null) {
            sql.append(" AND version = :expectedVersion");
        }
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString()).param("id", id);
        if (expectedVersion != null) {
            spec = spec.param("expectedVersion", expectedVersion);
        }
        return spec.update();
    }

    public int updateReportResultDone(long id, String token, BigDecimal overallScore, String dimensionScoresJson,
                                      String ruleMetricsJson, String reportJson, String guardReportJson,
                                      String aiModel, String promptVersion, String traceId) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_coach_sessions
                        SET status = 'COMPLETED', report_status = 'DONE', overall_score = :overallScore,
                            dimension_scores = CAST(:dimensionScores AS jsonb),
                            rule_metrics_json = CAST(:ruleMetrics AS jsonb),
                            report_json = CAST(:reportJson AS jsonb),
                            guard_report = CAST(:guardReport AS jsonb),
                            ai_model = :aiModel, prompt_version = :promptVersion, trace_id = :traceId,
                            error_message = NULL, completed_at = now(), version = version + 1, updated_at = now()
                        WHERE id = :id AND status = 'GENERATING_REPORT' AND active_report_token = :token
                        """)
                .param("overallScore", overallScore)
                .param("dimensionScores", dimensionScoresJson)
                .param("ruleMetrics", ruleMetricsJson)
                .param("reportJson", reportJson)
                .param("guardReport", guardReportJson)
                .param("aiModel", aiModel)
                .param("promptVersion", promptVersion)
                .param("traceId", traceId)
                .param("id", id)
                .param("token", token)
                .update();
    }

    public record PendingReport(long id, String taskToken) {}

    public List<PendingReport> expiredReports() {
        // The three entry points all update updated_at as they reserve a new task.
        return jdbcClient.sql("""
                        SELECT id, active_report_token FROM talent_svc.talent_coach_sessions
                        WHERE status = 'GENERATING_REPORT' AND active_report_token IS NOT NULL
                          AND updated_at < now() - interval '15 minutes'
                        ORDER BY updated_at, id LIMIT 100
                        """)
                .query((rs, i) -> new PendingReport(rs.getLong(1), rs.getString(2))).list();
    }

    public int updateReportResultFailed(long id, String token, String errorMessage) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_coach_sessions
                        SET status = 'REPORT_FAILED', report_status = 'FAILED', error_message = :errorMessage,
                            version = version + 1, updated_at = now()
                        WHERE id = :id AND status = 'GENERATING_REPORT' AND active_report_token = :token
                        """)
                .param("id", id)
                .param("token", token)
                .param("errorMessage", errorMessage)
                .update();
    }

    public void updateRuleMetrics(long id, String ruleMetricsJson) {
        jdbcClient.sql("""
                        UPDATE talent_svc.talent_coach_sessions
                        SET rule_metrics_json = CAST(:ruleMetrics AS jsonb)
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("ruleMetrics", ruleMetricsJson)
                .update();
    }

    // ------------------------------------------------------------------
    // KB 条目、规则配置、岗位、组织（只读 SELECT）
    // ------------------------------------------------------------------

    public Map<String, Object> findKbPackageInfo(long companyId, Long kbPackageId) {
        if (kbPackageId == null) {
            return null;
        }
        return jdbcClient.sql("""
                        SELECT p.id, p.name, p.version_no, p.status, p.is_default,
                               (SELECT MAX(p2.version_no) FROM talent_svc.talent_kb_packages p2
                                 WHERE p2.company_id = p.company_id AND p2.status = 'PUBLISHED') AS max_published_version
                        FROM talent_svc.talent_kb_packages p
                        WHERE p.company_id = :companyId AND p.id = :id
                        """)
                .param("companyId", companyId)
                .param("id", kbPackageId)
                .query((rs, rowNum) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("id", Long.class));
                    m.put("name", rs.getString("name"));
                    m.put("versionNo", rs.getObject("version_no", Integer.class));
                    m.put("status", rs.getString("status"));
                    m.put("isDefault", rs.getBoolean("is_default"));
                    m.put("maxPublishedVersionNo", rs.getObject("max_published_version", Integer.class));
                    return m;
                })
                .optional()
                .orElse(null);
    }

    public Long findDefaultPublishedKbPackageId(long companyId) {
        return jdbcClient.sql("""
                        SELECT id FROM talent_svc.talent_kb_packages
                        WHERE company_id = :companyId AND status = 'PUBLISHED'
                        ORDER BY is_default DESC, version_no DESC LIMIT 1
                        """)
                .param("companyId", companyId)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    public List<Map<String, Object>> findKbItems(long companyId, long packageId, List<String> kbTypes,
                                                 boolean onlyEnabled) {
        StringBuilder sql = new StringBuilder("SELECT * FROM talent_svc.talent_kb_items WHERE company_id = :companyId AND package_id = :packageId");
        if (kbTypes != null && !kbTypes.isEmpty()) {
            sql.append(" AND kb_type IN (:kbTypes)");
        }
        if (onlyEnabled) {
            sql.append(" AND enabled = TRUE");
        }
        sql.append(" ORDER BY id ASC");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString())
                .param("companyId", companyId)
                .param("packageId", packageId);
        if (kbTypes != null && !kbTypes.isEmpty()) {
            spec = spec.param("kbTypes", kbTypes);
        }
        return spec.query(kbItemMapper()).list();
    }

    public List<Map<String, Object>> findKbItemsByCode(long companyId, long packageId, List<String> itemCodes) {
        if (itemCodes == null || itemCodes.isEmpty()) {
            return List.of();
        }
        return jdbcClient.sql("""
                        SELECT * FROM talent_svc.talent_kb_items
                        WHERE company_id = :companyId AND package_id = :packageId AND item_code IN (:itemCodes)
                        ORDER BY id ASC
                        """)
                .param("companyId", companyId)
                .param("packageId", packageId)
                .param("itemCodes", itemCodes)
                .query(kbItemMapper())
                .list();
    }

    public String findPublishedScoreRule(long companyId, long ruleConfigId) {
        return scoreRule(companyId, ruleConfigId, true);
    }

    // Old sessions may already reference a draft. Only the session-bound ID is eligible.
    public String findRuleConfigJson(long companyId, long ruleConfigId) {
        return scoreRule(companyId, ruleConfigId, false);
    }

    private String scoreRule(long companyId, long ruleConfigId, boolean requirePublished) {
        return jdbcClient.sql("""
                        SELECT CAST(config_json AS text) FROM talent_svc.talent_rule_configs
                        WHERE company_id = :companyId AND id = :id AND rule_set = 'COACH_SCORE'
                          AND (:requirePublished = false OR status = 'PUBLISHED')
                          AND jsonb_typeof(config_json) = 'object'
                        """)
                .param("requirePublished", requirePublished)
                .param("companyId", companyId)
                .param("id", ruleConfigId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    public String findPositionTitle(long companyId, Long positionId) {
        if (positionId == null) {
            return null;
        }
        return jdbcClient.sql("SELECT position_name FROM talent_svc.talent_positions WHERE company_id = :companyId AND id = :id")
                .param("companyId", companyId)
                .param("id", positionId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    public Map<String, Object> findPositionByCode(long companyId, String positionCode) {
        if (positionCode == null || positionCode.isBlank()) {
            return null;
        }
        return jdbcClient.sql("""
                        SELECT id, position_code, position_name, job_family FROM talent_svc.talent_positions
                        WHERE company_id = :companyId AND position_code = :code
                        """)
                .param("companyId", companyId)
                .param("code", positionCode)
                .query((rs, rowNum) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("id", Long.class));
                    m.put("positionCode", rs.getString("position_code"));
                    m.put("positionName", rs.getString("position_name"));
                    m.put("jobFamily", rs.getString("job_family"));
                    return m;
                })
                .optional()
                .orElse(null);
    }

    public Long findOrgIdOfUser(long companyId, long userId) {
        return jdbcClient.sql("""
                        SELECT org_id FROM talent_svc.talent_employees
                        WHERE company_id = :companyId AND bound_user_id = :userId
                        ORDER BY id LIMIT 1
                        """)
                .param("companyId", companyId)
                .param("userId", userId)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    // ------------------------------------------------------------------
    // 人工复核（表 13，append-only）
    // ------------------------------------------------------------------

    public List<Map<String, Object>> listReviews(long sessionId) {
        return jdbcClient.sql("""
                        SELECT * FROM talent_svc.talent_coach_report_reviews
                        WHERE session_id = :sessionId ORDER BY id DESC
                        """)
                .param("sessionId", sessionId)
                .query(reviewMapper())
                .list();
    }

    public Map<String, Object> insertReview(long companyId, long sessionId, long reviewerUserId, String reviewScope,
                                            String dimensionCode, BigDecimal originalScore, BigDecimal reviewScore,
                                            String comment) {
        return jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_coach_report_reviews
                        (company_id, session_id, reviewer_user_id, review_scope, dimension_code,
                         original_score, review_score, comment)
                        VALUES (:companyId, :sessionId, :reviewerUserId, :reviewScope, :dimensionCode,
                                :originalScore, :reviewScore, :comment)
                        RETURNING *
                        """)
                .param("companyId", companyId)
                .param("sessionId", sessionId)
                .param("reviewerUserId", reviewerUserId)
                .param("reviewScope", reviewScope)
                .param("dimensionCode", dimensionCode)
                .param("originalScore", originalScore)
                .param("reviewScore", reviewScore)
                .param("comment", comment)
                .query(reviewMapper())
                .single();
    }

    // ------------------------------------------------------------------
    // RowMappers
    // ------------------------------------------------------------------

    private RowMapper<Map<String, Object>> scenarioMapper() {
        return (rs, rowNum) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", Long.class));
            m.put("companyId", rs.getObject("company_id", Long.class));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("scenarioType", rs.getString("scenario_type"));
            m.put("defaultMode", rs.getString("default_mode"));
            m.put("jobFamily", rs.getString("job_family"));
            m.put("positionId", rs.getObject("position_id", Long.class));
            m.put("kbPackageId", rs.getObject("kb_package_id", Long.class));
            m.put("ruleConfigId", rs.getObject("rule_config_id", Long.class));
            m.put("candidateStyle", rs.getString("candidate_style"));
            m.put("expectedCheckpoints", JsonSupport.parseListOfMaps(jsonText(rs, "expected_checkpoints")));
            m.put("maxTurns", rs.getObject("max_turns", Integer.class));
            m.put("enabled", rs.getBoolean("enabled"));
            m.put("version", rs.getObject("version", Long.class));
            m.put("createdAt", isoOrNull(rs.getObject("created_at", OffsetDateTime.class)));
            return m;
        };
    }

    private RowMapper<Map<String, Object>> candidateMapper() {
        return (rs, rowNum) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", Long.class));
            m.put("companyId", rs.getObject("company_id", Long.class));
            m.put("code", rs.getString("code"));
            m.put("label", rs.getString("label"));
            m.put("jobFamily", rs.getString("job_family"));
            m.put("positionId", rs.getObject("position_id", Long.class));
            m.put("resumeSnapshot", JsonSupport.parseMap(jsonText(rs, "resume_snapshot")));
            m.put("publicFacts", JsonSupport.parseListOfMaps(jsonText(rs, "public_facts")));
            m.put("hiddenLayers", JsonSupport.parseListOfMaps(jsonText(rs, "hidden_layers")));
            m.put("attractionConcerns", JsonSupport.parseListOfMaps(jsonText(rs, "attraction_concerns")));
            m.put("kbPackageId", rs.getObject("kb_package_id", Long.class));
            m.put("createdBy", rs.getObject("created_by", Long.class));
            m.put("version", rs.getObject("version", Long.class));
            m.put("createdAt", isoOrNull(rs.getObject("created_at", OffsetDateTime.class)));
            return m;
        };
    }

    private RowMapper<Map<String, Object>> kbItemMapper() {
        return (rs, rowNum) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", Long.class));
            m.put("packageId", rs.getObject("package_id", Long.class));
            m.put("companyId", rs.getObject("company_id", Long.class));
            m.put("itemCode", rs.getString("item_code"));
            m.put("kbType", rs.getString("kb_type"));
            m.put("title", rs.getString("title"));
            m.put("jobFamily", rs.getString("job_family"));
            m.put("jobLevel", rs.getString("job_level"));
            m.put("positionId", rs.getObject("position_id", Long.class));
            m.put("dimensionCode", rs.getString("dimension_code"));
            m.put("content", rs.getString("content"));
            m.put("structured", JsonSupport.parseMap(jsonText(rs, "structured")));
            m.put("weight", rs.getBigDecimal("weight"));
            m.put("enabled", rs.getBoolean("enabled"));
            return m;
        };
    }

    private RowMapper<Map<String, Object>> reviewMapper() {
        return (rs, rowNum) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", Long.class));
            m.put("reviewScope", rs.getString("review_scope"));
            m.put("dimensionCode", rs.getString("dimension_code"));
            m.put("originalScore", rs.getBigDecimal("original_score"));
            m.put("reviewScore", rs.getBigDecimal("review_score"));
            m.put("comment", rs.getString("comment"));
            m.put("reviewerUserId", rs.getObject("reviewer_user_id", Long.class));
            m.put("createdAt", isoOrNull(rs.getObject("created_at", OffsetDateTime.class)));
            return m;
        };
    }

    private static String isoOrNull(OffsetDateTime t) {
        return t == null ? null : t.toString();
    }

    private static String jsonText(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        return value instanceof String s ? s : value.toString();
    }

    public static List<String> nonNullStrings(List<String> input) {
        List<String> out = new ArrayList<>();
        if (input != null) {
            for (String s : input) {
                if (s != null && !s.isBlank()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }
}
