package com.zhipinyuntu.talent.development.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.zhipinyuntu.talent.development.DevJson;
import com.zhipinyuntu.talent.development.model.DevModels.CommInfo;
import com.zhipinyuntu.talent.development.model.DevModels.FollowUp;
import com.zhipinyuntu.talent.development.model.DevModels.CompetencyInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EvalInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.MeasureInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PlanInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RevisionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RuleConfigInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DEVELOPMENT 数据访问（仅本域写表 + 契约允许的白名单只读表）。
 *
 * <p>写表归属：{@code talent_dev_wishes / talent_dev_plans / talent_dev_plan_revisions /
 * talent_dev_communications} 以及管理者补录已核实项目的 {@code talent_employee_projects}（仅此一处 INSERT）。
 * 只读跨域表：{@code talent_employees / talent_orgs / talent_positions / talent_kb_packages /
 * talent_kb_items / talent_rule_configs}，以及发展历史评价唯一来源 {@code talent_official_evaluations}。
 * 本类绝不查询未审批校准草稿表或 AI 洞察 JSON 字段作为发展证据。</p>
 */
@Repository
public class DevRepository {

    private final JdbcClient jdbcClient;

    public DevRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    // ------------------------------------------------------------------ 参数记录

    public record WishInsert(long companyId, long employeeId, int versionNo, String status,
                             Long targetPositionId, String targetDirection, String rotationScope,
                             String preferredActionsJson, String careerInterestText, String concernsText,
                             LocalDate validUntil, String sourceType, long recordedBy) {
    }

    public record ProjectInsert(long companyId, long employeeId, String projectCode, String projectName,
                                String projectType, String roleInProject, LocalDate startDate, LocalDate endDate,
                                String outcomeSummary, String skillTagsJson, long verifiedBy) {
    }

    public record PlanInsert(long companyId, long employeeId, String planNo, int versionNo,
                             Long targetPositionId, long kbPackageId, long ruleConfigId, Long wishId,
                             String evidenceLevel, String evidenceSnapshotJson, String missingEvidenceJson,
                             String activeTaskToken, long createdBy) {
    }

    public record PlanCompletionUpdate(String status, String generationStatus, String missingEvidenceJson,
                                       String aiDraftJson, String currentDraftJson, String discussionGuideJson,
                                       String guardReportJson) {
    }

    public record PlanQuery(long companyId, boolean allCompanyScope, List<Long> orgIds,
                            Long employeeId, boolean sharedOnly, String status,
                            int limit, int offset) {
    }

    public record CommInsert(long companyId, long planId, long employeeId, String feedbackSource,
                             long authorUserId, String managerSummary, String employeeFeedback,
                             LocalDate nextReviewDate, FollowUp followUp) {
        public CommInsert(long companyId, long planId, long employeeId, String feedbackSource, long authorUserId,
                          String managerSummary, String employeeFeedback, LocalDate nextReviewDate) {
            this(companyId,planId,employeeId,feedbackSource,authorUserId,managerSummary,employeeFeedback,nextReviewDate,null);
        }
    }

    // ------------------------------------------------------------------ 锁

    public void advisoryLock(String lockKey) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtext(:lockKey))::text")
                .param("lockKey", lockKey)
                .query(String.class)
                .list();
    }

    // ------------------------------------------------------------------ 员工 / 组织 / 岗位（只读）

    private static final String EMP_SELECT = """
            SELECT e.id, e.company_id, e.employee_no, e.display_name, e.org_id,
                   o.org_name, e.position_id, p.position_name, e.job_family, e.job_level, e.bound_user_id
            FROM talent_svc.talent_employees e
            LEFT JOIN talent_svc.talent_orgs o ON o.id = e.org_id AND o.company_id = e.company_id
            LEFT JOIN talent_svc.talent_positions p ON p.id = e.position_id
            """;

    public EmployeeInfo findEmployee(long companyId, long employeeId) {
        return jdbcClient.sql(EMP_SELECT + " WHERE e.company_id = :companyId AND e.id = :employeeId")
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(this::mapEmployee)
                .optional()
                .orElse(null);
    }

    public List<EmployeeInfo> findScopedEmployees(long companyId, boolean allCompanyScope, List<Long> orgIds,
                                                  Long orgIdFilter, String keyword) {
        if (!allCompanyScope && (orgIds == null || orgIds.isEmpty())) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder(EMP_SELECT)
                .append(" WHERE e.company_id = :companyId");
        Map<String, Object> params = new HashMap<>();
        params.put("companyId", companyId);
        if (!allCompanyScope) {
            sql.append(" AND e.org_id IN (:orgIds)");
            params.put("orgIds", orgIds);
        }
        if (orgIdFilter != null) {
            sql.append(" AND e.org_id = :orgIdFilter");
            params.put("orgIdFilter", orgIdFilter);
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (STRPOS(LOWER(e.employee_no), LOWER(:keyword)) > 0"
                    + " OR STRPOS(LOWER(e.display_name), LOWER(:keyword)) > 0)");
            params.put("keyword", keyword.trim());
        }
        sql.append(" ORDER BY e.id");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql.toString());
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(this::mapEmployee).list();
    }

    private EmployeeInfo mapEmployee(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new EmployeeInfo(
                rs.getLong("id"),
                rs.getLong("company_id"),
                rs.getString("employee_no"),
                rs.getString("display_name"),
                rs.getLong("org_id"),
                rs.getString("org_name"),
                rs.getLong("position_id"),
                rs.getString("position_name"),
                rs.getString("job_family"),
                rs.getString("job_level"),
                (Long) rs.getObject("bound_user_id"));
    }

    public PositionInfo findPosition(long companyId, long positionId) {
        return jdbcClient.sql("""
                        SELECT id, position_code, position_name, job_family, org_id
                        FROM talent_svc.talent_positions
                        WHERE company_id = :companyId AND id = :positionId
                        """)
                .param("companyId", companyId)
                .param("positionId", positionId)
                .query((rs, rowNum) -> new PositionInfo(
                        rs.getLong("id"),
                        rs.getString("position_code"),
                        rs.getString("position_name"),
                        rs.getString("job_family"),
                        (Long) rs.getObject("org_id")))
                .optional()
                .orElse(null);
    }

    // ------------------------------------------------------------------ 正式评价（表 19 只读，唯一评价来源）

    private static final String EVAL_COLUMNS = """
            id, batch_id, batch_revision, period_label, performance_rating, potential_level, successor_readiness, approved_at
            """;

    public List<EvalInfo> findRecentOfficialEvaluations(long companyId, long employeeId, int limit) {
        return jdbcClient.sql("SELECT " + EVAL_COLUMNS + " FROM talent_svc.talent_official_evaluations "
                        + "WHERE company_id = :companyId AND employee_id = :employeeId "
                        + "ORDER BY approved_at DESC, id DESC LIMIT :limit")
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .param("limit", Math.max(1, limit))
                .query(this::mapEval)
                .list();
    }

    public long countOfficialEvaluations(long companyId, long employeeId) {
        Long cnt = jdbcClient.sql("SELECT COUNT(*) FROM talent_svc.talent_official_evaluations "
                        + "WHERE company_id = :companyId AND employee_id = :employeeId")
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(Long.class)
                .single();
        return cnt == null ? 0L : cnt;
    }

    public Map<Long, Long> countOfficialEvaluationsByCompany(long companyId) {
        List<Map.Entry<Long, Long>> rows = jdbcClient.sql("""
                        SELECT employee_id, COUNT(*) AS cnt
                        FROM talent_svc.talent_official_evaluations
                        WHERE company_id = :companyId
                        GROUP BY employee_id
                        """)
                .param("companyId", companyId)
                .query((rs, rowNum) -> Map.entry(rs.getLong("employee_id"), rs.getLong("cnt")))
                .list();
        Map<Long, Long> out = new HashMap<>();
        for (Map.Entry<Long, Long> e : rows) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    public Map<Long, EvalInfo> findLatestOfficialEvaluationMap(long companyId) {
        List<Map.Entry<Long, EvalInfo>> rows = jdbcClient.sql(
                        "SELECT DISTINCT ON (employee_id) employee_id, " + EVAL_COLUMNS
                                + " FROM talent_svc.talent_official_evaluations WHERE company_id = :companyId "
                                + "ORDER BY employee_id, approved_at DESC, id DESC")
                .param("companyId", companyId)
                .query((rs, rowNum) -> Map.entry(
                        rs.getLong("employee_id"),
                        mapEval(rs, rowNum)))
                .list();
        Map<Long, EvalInfo> out = new HashMap<>();
        for (Map.Entry<Long, EvalInfo> e : rows) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private EvalInfo mapEval(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new EvalInfo(
                rs.getLong("id"),
                (Long) rs.getObject("batch_id"),
                rs.getObject("batch_revision", Integer.class),
                rs.getString("period_label"),
                rs.getString("performance_rating"),
                rs.getString("potential_level"),
                rs.getString("successor_readiness"),
                rs.getObject("approved_at", OffsetDateTime.class));
    }

    // ------------------------------------------------------------------ 项目经历

    public List<ProjectInfo> findVerifiedProjects(long companyId, long employeeId) {
        return jdbcClient.sql("""
                        SELECT id, employee_id, project_code, project_name, project_type, role_in_project,
                               start_date, end_date, outcome_summary, verification_status, source_type
                        FROM talent_svc.talent_employee_projects
                        WHERE company_id = :companyId AND employee_id = :employeeId
                          AND verification_status = 'VERIFIED'
                        ORDER BY start_date DESC NULLS LAST, id DESC
                        """)
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(this::mapProject)
                .list();
    }

    /** Keep each approved source attached to the frozen evidence without multiplying projects. */
    public Map<Long, List<Long>> approvedProjectSources(long companyId, long employeeId) {
        var result = new java.util.LinkedHashMap<Long, List<Long>>();
        jdbcClient.sql("""
                SELECT s.project_id, s.batch_id
                FROM talent_svc.talent_project_import_sources s
                JOIN talent_svc.talent_employee_projects p ON p.id=s.project_id
                JOIN talent_svc.talent_inventory_batches b ON b.id=s.batch_id AND b.company_id=p.company_id
                WHERE p.company_id=:company AND p.employee_id=:employee AND p.verification_status='VERIFIED'
                  AND b.current_revision=s.revision AND b.status IN ('APPROVED','ARCHIVED')
                ORDER BY s.project_id,s.batch_id
                """).param("company", companyId).param("employee", employeeId)
                .query((rs, idx) -> Map.entry(rs.getLong(1), rs.getLong(2))).list()
                .forEach(entry -> result.computeIfAbsent(entry.getKey(), k -> new java.util.ArrayList<>()).add(entry.getValue()));
        return result;
    }

    public Map<Long, Long> countVerifiedProjectsByCompany(long companyId) {
        List<Map.Entry<Long, Long>> rows = jdbcClient.sql("""
                        SELECT employee_id, COUNT(*) AS cnt
                        FROM talent_svc.talent_employee_projects
                        WHERE company_id = :companyId AND verification_status = 'VERIFIED'
                        GROUP BY employee_id
                        """)
                .param("companyId", companyId)
                .query((rs, rowNum) -> Map.entry(rs.getLong("employee_id"), rs.getLong("cnt")))
                .list();
        Map<Long, Long> out = new HashMap<>();
        for (Map.Entry<Long, Long> e : rows) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private ProjectInfo mapProject(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new ProjectInfo(
                rs.getLong("id"),
                rs.getLong("employee_id"),
                rs.getString("project_code"),
                rs.getString("project_name"),
                rs.getString("project_type"),
                rs.getString("role_in_project"),
                rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class),
                rs.getString("outcome_summary"),
                rs.getString("verification_status"),
                rs.getString("source_type"));
    }

    public boolean existsProjectCode(long companyId, long employeeId, String projectCode) {
        Boolean exists = jdbcClient.sql("""
                        SELECT EXISTS (SELECT 1 FROM talent_svc.talent_employee_projects
                                       WHERE company_id = :companyId AND employee_id = :employeeId
                                         AND project_code = :projectCode)
                        """)
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .param("projectCode", projectCode)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    public long insertProject(ProjectInsert p) {
        Long id = jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_employee_projects
                        (company_id, employee_id, project_code, project_name, project_type, role_in_project,
                         start_date, end_date, outcome_summary, skill_tags, source_type, verification_status, verified_by)
                        VALUES (:companyId, :employeeId, :projectCode, :projectName, :projectType, :roleInProject,
                                :startDate, :endDate, :outcomeSummary, :skillTags::jsonb, 'MANAGER', 'VERIFIED', :verifiedBy)
                        RETURNING id
                        """)
                .param("companyId", p.companyId())
                .param("employeeId", p.employeeId())
                .param("projectCode", p.projectCode())
                .param("projectName", p.projectName())
                .param("projectType", p.projectType())
                .param("roleInProject", p.roleInProject())
                .param("startDate", p.startDate())
                .param("endDate", p.endDate())
                .param("outcomeSummary", p.outcomeSummary())
                .param("skillTags", p.skillTagsJson() == null ? "[]" : p.skillTagsJson())
                .param("verifiedBy", p.verifiedBy())
                .query(Long.class)
                .single();
        return id == null ? 0L : id;
    }

    // ------------------------------------------------------------------ 发展意愿

    private static final String WISH_COLUMNS = """
            id, company_id, employee_id, version_no, status, target_position_id, target_direction,
            rotation_scope, preferred_actions::text AS preferred_actions_json, career_interest_text, concerns_text,
            valid_until, source_type, recorded_by, created_at
            """;

    public WishInfo findLatestWish(long companyId, long employeeId) {
        return jdbcClient.sql("SELECT " + WISH_COLUMNS + " FROM talent_svc.talent_dev_wishes "
                        + "WHERE company_id = :companyId AND employee_id = :employeeId "
                        + "ORDER BY version_no DESC LIMIT 1")
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(this::mapWish)
                .optional()
                .orElse(null);
    }

    public WishInfo findWishById(long companyId, long wishId) {
        return jdbcClient.sql("SELECT " + WISH_COLUMNS + " FROM talent_svc.talent_dev_wishes "
                        + "WHERE company_id = :companyId AND id = :wishId")
                .param("companyId", companyId)
                .param("wishId", wishId)
                .query(this::mapWish)
                .optional()
                .orElse(null);
    }

    public List<WishInfo> findWishHistory(long companyId, long employeeId) {
        return jdbcClient.sql("SELECT " + WISH_COLUMNS + " FROM talent_svc.talent_dev_wishes "
                        + "WHERE company_id = :companyId AND employee_id = :employeeId "
                        + "ORDER BY version_no DESC, id DESC")
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(this::mapWish)
                .list();
    }

    public Map<Long, WishInfo> findLatestWishMap(long companyId) {
        List<Map.Entry<Long, WishInfo>> rows = jdbcClient.sql(
                        "SELECT DISTINCT ON (employee_id) " + WISH_COLUMNS
                                + " FROM talent_svc.talent_dev_wishes WHERE company_id = :companyId "
                                + "ORDER BY employee_id, version_no DESC, id DESC")
                .param("companyId", companyId)
                .query((rs, rowNum) -> Map.entry(rs.getLong("employee_id"), mapWish(rs, rowNum)))
                .list();
        Map<Long, WishInfo> out = new HashMap<>();
        for (Map.Entry<Long, WishInfo> e : rows) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    public record LatestPlanRef(long planId, String status) {
    }

    public Map<Long, LatestPlanRef> findLatestPlanRefMap(long companyId) {
        List<Map.Entry<Long, LatestPlanRef>> rows = jdbcClient.sql("""
                        SELECT DISTINCT ON (employee_id) id, employee_id, status
                        FROM talent_svc.talent_dev_plans
                        WHERE company_id = :companyId
                        ORDER BY employee_id, version_no DESC, id DESC
                        """)
                .param("companyId", companyId)
                .query((rs, rowNum) -> Map.entry(rs.getLong("employee_id"),
                        new LatestPlanRef(rs.getLong("id"), rs.getString("status"))))
                .list();
        Map<Long, LatestPlanRef> out = new HashMap<>();
        for (Map.Entry<Long, LatestPlanRef> e : rows) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    public Map<Long, PositionInfo> findAllPositionMap(long companyId) {
        List<PositionInfo> rows = jdbcClient.sql("""
                        SELECT id, position_code, position_name, job_family, org_id
                        FROM talent_svc.talent_positions
                        WHERE company_id = :companyId
                        """)
                .param("companyId", companyId)
                .query((rs, rowNum) -> new PositionInfo(
                        rs.getLong("id"),
                        rs.getString("position_code"),
                        rs.getString("position_name"),
                        rs.getString("job_family"),
                        (Long) rs.getObject("org_id")))
                .list();
        Map<Long, PositionInfo> out = new HashMap<>();
        for (PositionInfo p : rows) {
            out.put(p.id(), p);
        }
        return out;
    }

    public int maxWishVersionNo(long companyId, long employeeId) {
        Integer v = jdbcClient.sql("SELECT COALESCE(MAX(version_no), 0) FROM talent_svc.talent_dev_wishes "
                        + "WHERE company_id = :companyId AND employee_id = :employeeId")
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(Integer.class)
                .single();
        return v == null ? 0 : v;
    }

    public long insertWish(WishInsert w) {
        Long id = jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_dev_wishes
                        (company_id, employee_id, version_no, status, target_position_id, target_direction,
                         rotation_scope, preferred_actions, career_interest_text, concerns_text,
                         valid_until, source_type, recorded_by)
                        VALUES (:companyId, :employeeId, :versionNo, :status, :targetPositionId, :targetDirection,
                                :rotationScope, :preferredActions::jsonb, :careerInterestText, :concernsText,
                                :validUntil, :sourceType, :recordedBy)
                        RETURNING id
                        """)
                .param("companyId", w.companyId())
                .param("employeeId", w.employeeId())
                .param("versionNo", w.versionNo())
                .param("status", w.status())
                .param("targetPositionId", w.targetPositionId())
                .param("targetDirection", w.targetDirection())
                .param("rotationScope", w.rotationScope())
                .param("preferredActions", w.preferredActionsJson())
                .param("careerInterestText", w.careerInterestText())
                .param("concernsText", w.concernsText())
                .param("validUntil", w.validUntil())
                .param("sourceType", w.sourceType())
                .param("recordedBy", w.recordedBy())
                .query(Long.class)
                .single();
        return id == null ? 0L : id;
    }

    private WishInfo mapWish(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new WishInfo(
                rs.getLong("id"),
                rs.getLong("company_id"),
                rs.getLong("employee_id"),
                rs.getInt("version_no"),
                rs.getString("status"),
                (Long) rs.getObject("target_position_id"),
                rs.getString("target_direction"),
                rs.getString("rotation_scope"),
                DevJson.fromJson(rs.getString("preferred_actions_json"),
                        new TypeReference<List<String>>() { }, List.of()),
                rs.getString("career_interest_text"),
                rs.getString("concerns_text"),
                rs.getObject("valid_until", LocalDate.class),
                rs.getString("source_type"),
                rs.getLong("recorded_by"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    // ------------------------------------------------------------------ 知识包 / 知识条目 / 规则（只读）

    public KbPackageInfo findLockedKbPackage(long companyId) {
        return jdbcClient.sql("""
                        SELECT id, version_no, name, status, is_default
                        FROM talent_svc.talent_kb_packages
                        WHERE company_id = :companyId AND status = 'PUBLISHED'
                        ORDER BY is_default DESC, version_no DESC, id DESC
                        LIMIT 1
                        """)
                .param("companyId", companyId)
                .query(this::mapKbPackage)
                .optional()
                .orElse(null);
    }

    public KbPackageInfo findKbPackageById(long companyId, long id) {
        return jdbcClient.sql("""
                        SELECT id, version_no, name, status, is_default
                        FROM talent_svc.talent_kb_packages
                        WHERE company_id = :companyId AND id = :id
                        """)
                .param("companyId", companyId)
                .param("id", id)
                .query(this::mapKbPackage)
                .optional()
                .orElse(null);
    }

    private KbPackageInfo mapKbPackage(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new KbPackageInfo(
                rs.getLong("id"),
                rs.getInt("version_no"),
                rs.getString("name"),
                rs.getString("status"),
                rs.getBoolean("is_default"));
    }

    public List<CompetencyInfo> findCompetencyItems(long companyId, long packageId) {
        return jdbcClient.sql("""
                        SELECT id, item_code, title, dimension_code, content, job_family, position_id
                        FROM talent_svc.talent_kb_items
                        WHERE company_id = :companyId AND package_id = :packageId
                          AND kb_type = 'COMPETENCY' AND enabled = TRUE
                        ORDER BY id
                        """)
                .param("companyId", companyId)
                .param("packageId", packageId)
                .query((rs, rowNum) -> new CompetencyInfo(
                        rs.getLong("id"),
                        rs.getString("item_code"),
                        rs.getString("title"),
                        rs.getString("dimension_code"),
                        rs.getString("content"),
                        rs.getString("job_family"),
                        (Long) rs.getObject("position_id")))
                .list();
    }

    public List<MeasureInfo> findDevMeasureItems(long companyId, long packageId) {
        return jdbcClient.sql("""
                        SELECT item_code, title, content, job_family, dimension_code, structured::text AS structured_json
                        FROM talent_svc.talent_kb_items
                        WHERE company_id = :companyId AND package_id = :packageId
                          AND kb_type = 'DEV_MEASURE' AND enabled = TRUE
                        ORDER BY id
                        LIMIT 300
                        """)
                .param("companyId", companyId)
                .param("packageId", packageId)
                .query((rs, rowNum) -> new MeasureInfo(
                        rs.getString("item_code"),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getString("job_family"),
                        rs.getString("dimension_code"),
                        rs.getString("structured_json")))
                .list();
    }

    public RuleConfigInfo findActiveDevGateRule(long companyId) {
        return jdbcClient.sql("""
                        SELECT id, version_no, config_json::text AS config_json
                        FROM talent_svc.talent_rule_configs
                        WHERE company_id = :companyId AND rule_set = 'DEV_GATE' AND status = 'PUBLISHED'
                        ORDER BY is_active DESC, version_no DESC, id DESC
                        LIMIT 1
                        """)
                .param("companyId", companyId)
                .query((rs, rowNum) -> new RuleConfigInfo(
                        rs.getLong("id"),
                        rs.getInt("version_no"),
                        rs.getString("config_json")))
                .optional()
                .orElse(null);
    }

    public RuleConfigInfo findRuleConfigById(long companyId, long id) {
        return jdbcClient.sql("""
                        SELECT id, version_no, config_json::text AS config_json
                        FROM talent_svc.talent_rule_configs
                        WHERE company_id = :companyId AND id = :id
                        """)
                .param("companyId", companyId)
                .param("id", id)
                .query((rs, rowNum) -> new RuleConfigInfo(
                        rs.getLong("id"),
                        rs.getInt("version_no"),
                        rs.getString("config_json")))
                .optional()
                .orElse(null);
    }

    // ------------------------------------------------------------------ 发展计划

    private static final String PLAN_SELECT = """
            SELECT p.id, p.company_id, p.employee_id, e.org_id AS employee_org_id, e.employee_no, e.display_name,
                   cp.position_name AS current_position_name, e.job_family AS current_job_family,
                   e.job_level AS current_job_level, p.plan_no, p.version_no, p.target_position_id,
                   tp.position_name AS target_position_name, p.kb_package_id, p.rule_config_id, p.wish_id,
                   p.status, p.generation_status, p.active_task_token, p.evidence_level,
                   p.evidence_snapshot::text AS evidence_snapshot_json, p.missing_evidence::text AS missing_evidence_json,
                   p.ai_draft_json::text AS ai_draft_json, p.current_draft_json::text AS current_draft_json,
                   p.discussion_guide_json::text AS discussion_guide_json, p.guard_report::text AS guard_report_json,
                   p.manager_summary, p.confirmed_by, p.confirmed_at, p.shared_with_employee, p.created_by,
                   p.version, p.created_at, p.updated_at
            FROM talent_svc.talent_dev_plans p
            LEFT JOIN talent_svc.talent_employees e ON e.id = p.employee_id AND e.company_id = p.company_id
            LEFT JOIN talent_svc.talent_positions cp ON cp.id = e.position_id
            LEFT JOIN talent_svc.talent_positions tp ON tp.id = p.target_position_id
            """;

    public PlanInfo findPlan(long companyId, long planId) {
        return jdbcClient.sql(PLAN_SELECT + " WHERE p.company_id = :companyId AND p.id = :planId")
                .param("companyId", companyId)
                .param("planId", planId)
                .query(this::mapPlan)
                .optional()
                .orElse(null);
    }

    public PlanInfo lockPlan(long companyId, long planId) {
        return jdbcClient.sql(PLAN_SELECT + " WHERE p.company_id=:companyId AND p.id=:planId FOR UPDATE OF p")
                .param("companyId",companyId).param("planId",planId).query(this::mapPlan).optional().orElse(null);
    }

    public PlanInfo findPlanById(long planId) {
        return jdbcClient.sql(PLAN_SELECT + " WHERE p.id = :planId")
                .param("planId", planId)
                .query(this::mapPlan)
                .optional()
                .orElse(null);
    }

    private String planWhere(PlanQuery q, Map<String, Object> params) {
        StringBuilder where = new StringBuilder(" WHERE p.company_id = :companyId");
        params.put("companyId", q.companyId());
        if (!q.allCompanyScope()) {
            List<Long> orgs = q.orgIds() == null ? List.of() : q.orgIds();
            if (orgs.isEmpty()) {
                where.append(" AND 1 = 0");
            } else {
                where.append(" AND e.org_id IN (:orgIds)");
                params.put("orgIds", orgs);
            }
        }
        if (q.employeeId() != null) {
            where.append(" AND p.employee_id = :employeeId");
            params.put("employeeId", q.employeeId());
        }
        if (q.sharedOnly()) {
            where.append(" AND p.shared_with_employee = TRUE AND p.status IN ('CONFIRMED','COMMUNICATED')");
        }
        if (q.status() != null && !q.status().isBlank()) {
            where.append(" AND p.status = :status");
            params.put("status", q.status().trim());
        }
        return where.toString();
    }

    public long countPlans(PlanQuery q) {
        Map<String, Object> params = new HashMap<>();
        String where = planWhere(q, params);
        JdbcClient.StatementSpec spec = jdbcClient.sql(
                "SELECT COUNT(*) FROM talent_svc.talent_dev_plans p "
                        + "LEFT JOIN talent_svc.talent_employees e ON e.id = p.employee_id AND e.company_id = p.company_id "
                        + where);
        for (Map.Entry<String, Object> en : params.entrySet()) {
            spec = spec.param(en.getKey(), en.getValue());
        }
        Long cnt = spec.query(Long.class).single();
        return cnt == null ? 0L : cnt;
    }

    public List<PlanInfo> listPlans(PlanQuery q) {
        Map<String, Object> params = new HashMap<>();
        String where = planWhere(q, params);
        String limitSql = q.limit() > 0
                ? " ORDER BY p.created_at DESC, p.id DESC LIMIT :limit OFFSET :offset"
                : " ORDER BY p.version_no DESC, p.id DESC";
        JdbcClient.StatementSpec spec = jdbcClient.sql(PLAN_SELECT + where + limitSql);
        for (Map.Entry<String, Object> en : params.entrySet()) {
            spec = spec.param(en.getKey(), en.getValue());
        }
        if (q.limit() > 0) {
            spec = spec.param("limit", q.limit()).param("offset", Math.max(0, q.offset()));
        }
        return spec.query(this::mapPlan).list();
    }

    public List<PlanInfo> findSharedPlansForEmployee(long companyId, long employeeId) {
        return jdbcClient.sql(PLAN_SELECT + """
                         WHERE p.company_id = :companyId AND p.employee_id = :employeeId
                           AND p.shared_with_employee = TRUE AND p.status IN ('CONFIRMED','COMMUNICATED')
                         ORDER BY p.version_no DESC, p.id DESC
                        """)
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(this::mapPlan)
                .list();
    }

    public int maxPlanVersionNo(long companyId, long employeeId) {
        Integer v = jdbcClient.sql("SELECT COALESCE(MAX(version_no), 0) FROM talent_svc.talent_dev_plans "
                        + "WHERE company_id = :companyId AND employee_id = :employeeId")
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .query(Integer.class)
                .single();
        return v == null ? 0 : v;
    }

    public PlanInfo findPlanByIdempotencyKey(long companyId, long employeeId, String idempotencyKey) {
        return jdbcClient.sql(PLAN_SELECT + """
                         WHERE p.company_id = :companyId AND p.employee_id = :employeeId
                           AND p.evidence_snapshot->>'idempotencyKey' = :idempotencyKey
                         ORDER BY p.id DESC LIMIT 1
                        """)
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .param("idempotencyKey", idempotencyKey)
                .query(this::mapPlan)
                .optional()
                .orElse(null);
    }

    public PlanInfo findRecentGeneratingPlan(long companyId, long employeeId, Long targetPositionId,
                                             Long wishId, int seconds) {
        return jdbcClient.sql(PLAN_SELECT + """
                         WHERE p.company_id = :companyId AND p.employee_id = :employeeId
                           AND p.status = 'GENERATING'
                           AND p.created_at >= now() - (:seconds * interval '1 second')
                           AND p.target_position_id IS NOT DISTINCT FROM :targetPositionId
                           AND p.wish_id IS NOT DISTINCT FROM :wishId
                         ORDER BY p.id DESC LIMIT 1
                        """)
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .param("seconds", seconds)
                .param("targetPositionId", targetPositionId)
                .param("wishId", wishId)
                .query(this::mapPlan)
                .optional()
                .orElse(null);
    }

    public long insertPlan(PlanInsert p) {
        Long id = jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_dev_plans
                        (company_id, employee_id, plan_no, version_no, target_position_id, kb_package_id,
                         rule_config_id, wish_id, status, generation_status, active_task_token, evidence_level,
                         evidence_snapshot, missing_evidence, shared_with_employee, created_by)
                        VALUES (:companyId, :employeeId, :planNo, :versionNo, :targetPositionId, :kbPackageId,
                                :ruleConfigId, :wishId, 'GENERATING', 'PENDING', :activeTaskToken, :evidenceLevel,
                                :evidenceSnapshot::jsonb, :missingEvidence::jsonb, FALSE, :createdBy)
                        RETURNING id
                        """)
                .param("companyId", p.companyId())
                .param("employeeId", p.employeeId())
                .param("planNo", p.planNo())
                .param("versionNo", p.versionNo())
                .param("targetPositionId", p.targetPositionId())
                .param("kbPackageId", p.kbPackageId())
                .param("ruleConfigId", p.ruleConfigId())
                .param("wishId", p.wishId())
                .param("evidenceLevel", p.evidenceLevel())
                .param("evidenceSnapshot", p.evidenceSnapshotJson())
                .param("missingEvidence", p.missingEvidenceJson() == null ? "[]" : p.missingEvidenceJson())
                .param("activeTaskToken", p.activeTaskToken())
                .param("createdBy", p.createdBy())
                .query(Long.class)
                .single();
        return id == null ? 0L : id;
    }

    public boolean casCompletePlan(long planId, String taskToken, PlanCompletionUpdate u) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_dev_plans
                        SET status = :status, generation_status = :generationStatus,
                            missing_evidence = :missingEvidence::jsonb,
                            ai_draft_json = :aiDraft::jsonb,
                            current_draft_json = :currentDraft::jsonb,
                            discussion_guide_json = :discussionGuide::jsonb,
                            guard_report = :guardReport::jsonb,
                            version = version + 1, updated_at = now()
                        WHERE id = :id AND active_task_token = :taskToken AND status = 'GENERATING'
                        """)
                .param("status", u.status())
                .param("generationStatus", u.generationStatus())
                .param("missingEvidence", u.missingEvidenceJson() == null ? "[]" : u.missingEvidenceJson())
                .param("aiDraft", u.aiDraftJson())
                .param("currentDraft", u.currentDraftJson())
                .param("discussionGuide", u.discussionGuideJson())
                .param("guardReport", u.guardReportJson())
                .param("id", planId)
                .param("taskToken", taskToken)
                .update() == 1;
    }

    public boolean casSaveDraft(long planId, long expectedVersion, String currentDraftJson) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_dev_plans
                        SET current_draft_json = :currentDraft::jsonb,
                            version = version + 1, updated_at = now()
                        WHERE id = :id AND version = :expectedVersion AND status = 'DRAFT'
                        """)
                .param("currentDraft", currentDraftJson)
                .param("id", planId)
                .param("expectedVersion", expectedVersion)
                .update() == 1;
    }

    public boolean casConfirmPlan(long planId, long expectedVersion, String currentDraftJson,
                                  String managerSummary, long confirmedBy, boolean sharedWithEmployee) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_dev_plans
                        SET status = 'CONFIRMED', current_draft_json = :currentDraft::jsonb,
                            manager_summary = :managerSummary, confirmed_by = :confirmedBy,
                            confirmed_at = now(), shared_with_employee = :shared, version = version + 1,
                            updated_at = now()
                        WHERE id = :id AND version = :expectedVersion AND status = 'DRAFT'
                        """)
                .param("currentDraft", currentDraftJson)
                .param("managerSummary", managerSummary)
                .param("confirmedBy", confirmedBy)
                .param("shared", sharedWithEmployee)
                .param("id", planId)
                .param("expectedVersion", expectedVersion)
                .update() == 1;
    }

    public void updatePlanAfterCommunication(long planId, boolean updateManagerSummary,
                                             String managerSummary, String newStatus) {
        jdbcClient.sql("""
                        UPDATE talent_svc.talent_dev_plans
                        SET manager_summary = CASE WHEN :setSummary THEN CAST(:managerSummary AS varchar)
                                                   ELSE manager_summary END,
                            status = :status, version = version + 1, updated_at = now()
                        WHERE id = :id
                        """)
                .param("setSummary", updateManagerSummary)
                .param("managerSummary", managerSummary)
                .param("status", newStatus)
                .param("id", planId)
                .update();
    }

    private PlanInfo mapPlan(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new PlanInfo(
                rs.getLong("id"),
                rs.getLong("company_id"),
                rs.getLong("employee_id"),
                (Long) rs.getObject("employee_org_id"),
                rs.getString("employee_no"),
                rs.getString("display_name"),
                rs.getString("current_position_name"),
                rs.getString("current_job_family"),
                rs.getString("current_job_level"),
                rs.getString("plan_no"),
                rs.getInt("version_no"),
                (Long) rs.getObject("target_position_id"),
                rs.getString("target_position_name"),
                rs.getLong("kb_package_id"),
                rs.getLong("rule_config_id"),
                (Long) rs.getObject("wish_id"),
                rs.getString("status"),
                rs.getString("generation_status"),
                rs.getString("active_task_token"),
                rs.getString("evidence_level"),
                rs.getString("evidence_snapshot_json"),
                rs.getString("missing_evidence_json"),
                rs.getString("ai_draft_json"),
                rs.getString("current_draft_json"),
                rs.getString("discussion_guide_json"),
                rs.getString("guard_report_json"),
                rs.getString("manager_summary"),
                (Long) rs.getObject("confirmed_by"),
                rs.getObject("confirmed_at", OffsetDateTime.class),
                rs.getBoolean("shared_with_employee"),
                rs.getLong("created_by"),
                rs.getLong("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    // ------------------------------------------------------------------ 修订历史（只追加）

    public int maxRevisionNo(long planId) {
        Integer v = jdbcClient.sql("SELECT COALESCE(MAX(revision), 0) FROM talent_svc.talent_dev_plan_revisions "
                        + "WHERE plan_id = :planId")
                .param("planId", planId)
                .query(Integer.class)
                .single();
        return v == null ? 0 : v;
    }

    public void insertRevision(long companyId, long planId, int revision, Long editorId,
                               String editNote, String draftSnapshotJson, String diffSummaryJson) {
        jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_dev_plan_revisions
                        (company_id, plan_id, revision, editor_id, edit_note, draft_snapshot, diff_summary)
                        VALUES (:companyId, :planId, :revision, :editorId, :editNote,
                                :draftSnapshot::jsonb, :diffSummary::jsonb)
                        """)
                .param("companyId", companyId)
                .param("planId", planId)
                .param("revision", revision)
                .param("editorId", editorId)
                .param("editNote", editNote)
                .param("draftSnapshot", draftSnapshotJson)
                .param("diffSummary", diffSummaryJson == null ? "{}" : diffSummaryJson)
                .update();
    }

    private static final String REV_COLUMNS = """
            id, plan_id, revision, editor_id, edit_note,
            draft_snapshot::text AS draft_snapshot_json, diff_summary::text AS diff_summary_json, created_at
            """;

    public List<RevisionInfo> findRevisions(long planId) {
        return jdbcClient.sql("SELECT " + REV_COLUMNS + " FROM talent_svc.talent_dev_plan_revisions "
                        + "WHERE plan_id = :planId ORDER BY revision DESC, id DESC")
                .param("planId", planId)
                .query(this::mapRevision)
                .list();
    }

    public RevisionInfo findRevision(long planId, int revision) {
        return jdbcClient.sql("SELECT " + REV_COLUMNS + " FROM talent_svc.talent_dev_plan_revisions "
                        + "WHERE plan_id = :planId AND revision = :revision")
                .param("planId", planId)
                .param("revision", revision)
                .query(this::mapRevision)
                .optional()
                .orElse(null);
    }

    private RevisionInfo mapRevision(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new RevisionInfo(
                rs.getLong("id"),
                rs.getLong("plan_id"),
                rs.getInt("revision"),
                (Long) rs.getObject("editor_id"),
                rs.getString("edit_note"),
                rs.getString("draft_snapshot_json"),
                rs.getString("diff_summary_json"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    // ------------------------------------------------------------------ 沟通流水（只追加）

    public long insertCommunication(CommInsert c) {
        FollowUp f = c.followUp();
        Long id = jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_dev_communications
                        (company_id, plan_id, employee_id, feedback_source, author_user_id,
                         manager_summary, employee_feedback, next_review_date, action_key, confirmed_revision, client_event_id,
                         previous_manager_event_id,action_status,owner_role,review_result)
                        VALUES (:companyId, :planId, :employeeId, :feedbackSource, :authorUserId,
                                :managerSummary, :employeeFeedback, :nextReviewDate,:key,:revision,:event,
                                :previous,:status,:owner,:result)
                        RETURNING id
                        """)
                .param("companyId", c.companyId())
                .param("planId", c.planId())
                .param("employeeId", c.employeeId())
                .param("feedbackSource", c.feedbackSource())
                .param("authorUserId", c.authorUserId())
                .param("managerSummary", c.managerSummary())
                .param("employeeFeedback", c.employeeFeedback())
                .param("nextReviewDate", c.nextReviewDate())
                .param("key", f==null ? null : f.actionKey()).param("revision", f==null ? null : f.confirmedRevision())
                .param("event", f==null ? null : f.clientEventId()).param("previous", f==null ? null : f.previousManagerEventId())
                .param("status", f==null ? null : f.actionStatus()).param("owner", f==null ? null : f.ownerRole())
                .param("result", f==null ? null : f.reviewResult())
                .query(Long.class)
                .single();
        return id == null ? 0L : id;
    }

    private static final String COMM_COLUMNS = """
            id, plan_id, employee_id, feedback_source, author_user_id,
            manager_summary, employee_feedback, next_review_date, created_at,
            action_key,confirmed_revision,client_event_id,previous_manager_event_id,action_status,owner_role,review_result
            """;

    public List<CommInfo> findCommunicationsByPlan(long planId) {
        return jdbcClient.sql("SELECT " + COMM_COLUMNS + " FROM talent_svc.talent_dev_communications "
                        + "WHERE plan_id = :planId ORDER BY created_at ASC, id ASC")
                .param("planId", planId)
                .query(this::mapComm)
                .list();
    }

    public Map<Long, List<CommInfo>> findCommunicationsByPlanIds(Collection<Long> planIds) {
        if (planIds == null || planIds.isEmpty()) {
            return Map.of();
        }
        List<Long> distinct = new ArrayList<>(planIds);
        List<CommInfo> rows = jdbcClient.sql("SELECT " + COMM_COLUMNS + " FROM talent_svc.talent_dev_communications "
                        + "WHERE plan_id IN (:planIds) ORDER BY created_at ASC, id ASC")
                .param("planIds", distinct)
                .query(this::mapComm)
                .list();
        Map<Long, List<CommInfo>> out = new LinkedHashMap<>();
        for (CommInfo c : rows) {
            out.computeIfAbsent(c.planId(), k -> new ArrayList<>()).add(c);
        }
        return out;
    }

    private CommInfo mapComm(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new CommInfo(
                rs.getLong("id"),
                rs.getLong("plan_id"),
                rs.getLong("employee_id"),
                rs.getString("feedback_source"),
                rs.getLong("author_user_id"),
                rs.getString("manager_summary"),
                rs.getString("employee_feedback"),
                rs.getObject("next_review_date", LocalDate.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("action_key")==null ? null : new FollowUp(
                        rs.getString("action_key"),rs.getInt("confirmed_revision"),rs.getString("client_event_id"),
                        rs.getObject("previous_manager_event_id",Long.class),rs.getString("action_status"),
                        rs.getString("owner_role"),rs.getString("review_result")));
    }
}
