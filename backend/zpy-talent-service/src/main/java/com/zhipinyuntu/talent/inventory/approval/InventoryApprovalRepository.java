package com.zhipinyuntu.talent.inventory.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.parseMap;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.str;

/**
 * 盘点校准与审批流程 SQL 仓储（所有 SQL 显式带 talent_svc. 前缀并参数化）。
 */
@Repository
public class InventoryApprovalRepository {

    public record BatchInfo(
            long id,
            long companyId,
            String batchNo,
            String periodLabel,
            Long scopeOrgId,
            String status,
            int currentRevision,
            Long activeRuleConfigId,
            String dataHash,
            Long submittedBy,
            String submitSnapshotHash,
            long version) {
    }

    public record StagingRowInfo(
            long id,
            String entityType,
            String bizKey,
            String rawJson,
            Map<String, Object> parsedJson) {
    }

    public record CalibrationInfo(
            long id,
            String employeeRowKey,
            String basePerf,
            String basePotential,
            String baseReadiness,
            String proposedPerf,
            String proposedPotential,
            String proposedReadiness,
            String reasonCode,
            String reasonDetail,
            String evidenceNote,
            String attachmentKeysJson,
            long version,
            Object createdAt,
            Object updatedAt,
            String displayName,
            String orgName) {
    }

    public record IssueStats(long empCount, long openBlocker, long openWarning, long openTotal) {
    }

    public record PositionRef(long id, String jobFamily, Long orgId) {
    }

    public record ApprovalRow(
            long id,
            int revision,
            String action,
            String fromStatus,
            String toStatus,
            long operatorId,
            String operatorName,
            String comment,
            Object createdAt) {
    }

    private static final String BATCH_COLUMNS = """
            SELECT id, company_id, batch_no, period_label, scope_org_id, status, current_revision,
                   active_rule_config_id, data_hash, submitted_by, submit_snapshot_hash, version
            FROM talent_svc.talent_inventory_batches
            """;

    private static final String CALIBRATION_SELECT = """
            SELECT c.id, c.employee_row_key, c.base_perf, c.base_potential, c.base_readiness,
                   c.proposed_perf, c.proposed_potential, c.proposed_readiness,
                   c.reason_code, c.reason_detail, c.evidence_note, c.attachment_keys::text AS attachment_keys_text,
                   c.version, c.created_at, c.updated_at,
                   s.parsed_json->>'display_name' AS display_name,
                   o.org_name AS org_name
            FROM talent_svc.talent_inventory_calibrations c
            LEFT JOIN LATERAL (
              SELECT st.parsed_json
              FROM talent_svc.talent_inventory_staging_rows st
              WHERE st.batch_id = c.batch_id AND st.revision = c.revision
                AND st.entity_type = 'EMPLOYEE'
                AND (st.biz_key = c.employee_row_key OR st.parsed_json->>'employee_no' = c.employee_row_key)
              ORDER BY st.id LIMIT 1
            ) s ON TRUE
            LEFT JOIN talent_svc.talent_orgs o
              ON o.company_id = c.company_id AND o.org_code = (s.parsed_json->>'org_code')
            WHERE c.batch_id = :batchId AND c.revision = :revision
            """;

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public InventoryApprovalRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public Optional<BatchInfo> findBatch(long companyId, long batchId) {
        return jdbcClient.sql(BATCH_COLUMNS + " WHERE company_id = :company AND id = :id")
                .param("company", companyId).param("id", batchId)
                .query((rs, rn) -> mapBatch(rs))
                .optional();
    }

    public Optional<BatchInfo> findBatchForUpdate(long companyId, long batchId) {
        return jdbcClient.sql(BATCH_COLUMNS + " WHERE company_id = :company AND id = :id FOR UPDATE")
                .param("company", companyId).param("id", batchId)
                .query((rs, rn) -> mapBatch(rs))
                .optional();
    }

    private BatchInfo mapBatch(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new BatchInfo(
                rs.getLong("id"),
                rs.getLong("company_id"),
                rs.getString("batch_no"),
                rs.getString("period_label"),
                (Long) rs.getObject("scope_org_id"),
                rs.getString("status"),
                rs.getInt("current_revision"),
                (Long) rs.getObject("active_rule_config_id"),
                rs.getString("data_hash"),
                (Long) rs.getObject("submitted_by"),
                rs.getString("submit_snapshot_hash"),
                rs.getLong("version"));
    }

    public List<CalibrationInfo> findCalibrations(long batchId, int revision) {
        return jdbcClient.sql(CALIBRATION_SELECT + " ORDER BY c.employee_row_key ASC")
                .param("batchId", batchId)
                .param("revision", revision)
                .query((rs, rn) -> mapCalibration(rs))
                .list();
    }

    public Optional<CalibrationInfo> findCalibration(long batchId, int revision, String employeeRowKey) {
        return jdbcClient.sql(CALIBRATION_SELECT + " AND c.employee_row_key = :employeeRowKey ORDER BY c.id LIMIT 1")
                .param("batchId", batchId)
                .param("revision", revision)
                .param("employeeRowKey", employeeRowKey)
                .query((rs, rn) -> mapCalibration(rs))
                .optional();
    }

    private CalibrationInfo mapCalibration(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CalibrationInfo(
                rs.getLong("id"),
                rs.getString("employee_row_key"),
                rs.getString("base_perf"),
                rs.getString("base_potential"),
                rs.getString("base_readiness"),
                rs.getString("proposed_perf"),
                rs.getString("proposed_potential"),
                rs.getString("proposed_readiness"),
                rs.getString("reason_code"),
                rs.getString("reason_detail"),
                rs.getString("evidence_note"),
                rs.getString("attachment_keys_text"),
                rs.getLong("version"),
                rs.getObject("created_at"),
                rs.getObject("updated_at"),
                rs.getString("display_name"),
                rs.getString("org_name"));
    }

    public void upsertCalibration(long companyId, long batchId, int revision, String employeeRowKey,
                                  String basePerf, String basePotential, String baseReadiness,
                                  String proposedPerf, String proposedPotential, String proposedReadiness,
                                  String reasonCode, String reasonDetail, String evidenceNote,
                                  String attachmentKeysJson, long operatorId) {
        jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_inventory_calibrations (
                          company_id, batch_id, revision, employee_row_key,
                          base_perf, base_potential, base_readiness,
                          proposed_perf, proposed_potential, proposed_readiness,
                          reason_code, reason_detail, evidence_note, attachment_keys,
                          created_by, updated_by
                        ) VALUES (
                          :companyId, :batchId, :revision, :employeeRowKey,
                          :basePerf, :basePotential, :baseReadiness,
                          :proposedPerf, :proposedPotential, :proposedReadiness,
                          :reasonCode, :reasonDetail, :evidenceNote, :attachmentKeys::jsonb,
                          :operatorId, :operatorId
                        )
                        ON CONFLICT (batch_id, revision, employee_row_key) DO UPDATE SET
                          base_perf = EXCLUDED.base_perf,
                          base_potential = EXCLUDED.base_potential,
                          base_readiness = EXCLUDED.base_readiness,
                          proposed_perf = EXCLUDED.proposed_perf,
                          proposed_potential = EXCLUDED.proposed_potential,
                          proposed_readiness = EXCLUDED.proposed_readiness,
                          reason_code = EXCLUDED.reason_code,
                          reason_detail = EXCLUDED.reason_detail,
                          evidence_note = EXCLUDED.evidence_note,
                          attachment_keys = EXCLUDED.attachment_keys,
                          updated_by = EXCLUDED.updated_by,
                          version = talent_inventory_calibrations.version + 1,
                          updated_at = now()
                        """)
                .param("companyId", companyId)
                .param("batchId", batchId)
                .param("revision", revision)
                .param("employeeRowKey", employeeRowKey)
                .param("basePerf", basePerf)
                .param("basePotential", basePotential)
                .param("baseReadiness", baseReadiness)
                .param("proposedPerf", proposedPerf)
                .param("proposedPotential", proposedPotential)
                .param("proposedReadiness", proposedReadiness)
                .param("reasonCode", reasonCode)
                .param("reasonDetail", reasonDetail)
                .param("evidenceNote", evidenceNote)
                .param("attachmentKeys", attachmentKeysJson)
                .param("operatorId", operatorId)
                .update();
    }

    public int markBatchCalibrating(long batchId) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET status = 'CALIBRATING', version = version + 1, updated_at = now()
                        WHERE id = :batchId AND status IN ('DRAFT_IMPORT', 'DATA_CHECKED', 'REJECTED')
                        """)
                .param("batchId", batchId)
                .update();
    }

    public Optional<StagingRowInfo> findEmployeeStagingRow(long batchId, int revision, String employeeNo) {
        return jdbcClient.sql("""
                        SELECT id, entity_type, biz_key, raw_json::text AS raw_text, parsed_json::text AS parsed_text
                        FROM talent_svc.talent_inventory_staging_rows
                        WHERE batch_id = :batchId AND revision = :revision AND entity_type = 'EMPLOYEE'
                          AND (biz_key = :employeeNo OR parsed_json->>'employee_no' = :employeeNo)
                        ORDER BY id LIMIT 1
                        """)
                .param("batchId", batchId)
                .param("revision", revision)
                .param("employeeNo", employeeNo)
                .query((rs, rn) -> mapStaging(rs.getLong("id"), rs.getString("entity_type"), rs.getString("biz_key"),
                        rs.getString("raw_text"), rs.getString("parsed_text")))
                .optional();
    }

    public List<StagingRowInfo> findStagingRows(long batchId, int revision, String entityType) {
        return jdbcClient.sql("""
                        SELECT id, entity_type, biz_key, raw_json::text AS raw_text, parsed_json::text AS parsed_text
                        FROM talent_svc.talent_inventory_staging_rows
                        WHERE batch_id = :batchId AND revision = :revision AND entity_type = :entityType
                        ORDER BY id ASC
                        """)
                .param("batchId", batchId)
                .param("revision", revision)
                .param("entityType", entityType)
                .query((rs, rn) -> mapStaging(rs.getLong("id"), rs.getString("entity_type"), rs.getString("biz_key"),
                        rs.getString("raw_text"), rs.getString("parsed_text")))
                .list();
    }

    private StagingRowInfo mapStaging(long id, String entityType, String bizKey, String rawJson, String parsedText) {
        return new StagingRowInfo(id, entityType, bizKey, rawJson, parseMap(objectMapper, parsedText));
    }

    public IssueStats issueStats(long batchId, int revision) {
        return jdbcClient.sql("""
                        SELECT
                          (SELECT count(*) FROM talent_svc.talent_inventory_staging_rows
                           WHERE batch_id = :batchId AND revision = :revision AND entity_type = 'EMPLOYEE') AS emp_count,
                          count(*) FILTER (WHERE severity = 'BLOCKER' AND status = 'OPEN') AS open_blocker,
                          count(*) FILTER (WHERE severity = 'WARNING' AND status = 'OPEN') AS open_warning,
                          count(*) FILTER (WHERE status = 'OPEN') AS open_total
                        FROM talent_svc.talent_inventory_issues
                        WHERE batch_id = :batchId AND revision = :revision
                        """)
                .param("batchId", batchId)
                .param("revision", revision)
                .query((rs, rn) -> new IssueStats(
                        rs.getLong("emp_count"),
                        rs.getLong("open_blocker"),
                        rs.getLong("open_warning"),
                        rs.getLong("open_total")))
                .list()
                .stream()
                .findFirst()
                .orElse(new IssueStats(0L, 0L, 0L, 0L));
    }

    public Optional<Long> findOrgIdByCode(long companyId, String orgCode) {
        if (str(orgCode) == null) {
            return Optional.empty();
        }
        return jdbcClient.sql("SELECT id FROM talent_svc.talent_orgs WHERE company_id = :companyId AND org_code = :orgCode")
                .param("companyId", companyId)
                .param("orgCode", orgCode)
                .query(Long.class)
                .optional();
    }

    public Optional<PositionRef> findPositionByCode(long companyId, String positionCode) {
        if (str(positionCode) == null) {
            return Optional.empty();
        }
        return jdbcClient.sql("""
                        SELECT id, job_family, org_id FROM talent_svc.talent_positions
                        WHERE company_id = :companyId AND position_code = :positionCode
                        """)
                .param("companyId", companyId)
                .param("positionCode", positionCode)
                .query((rs, rn) -> new PositionRef(
                        rs.getLong("id"), rs.getString("job_family"), (Long) rs.getObject("org_id")))
                .optional();
    }

    public Optional<Long> findEmployeeId(long companyId, String employeeNo) {
        return jdbcClient.sql("""
                        SELECT id FROM talent_svc.talent_employees
                        WHERE company_id = :companyId AND employee_no = :employeeNo
                        """)
                .param("companyId", companyId)
                .param("employeeNo", employeeNo)
                .query(Long.class)
                .optional();
    }

    public void insertEmployee(long companyId, String employeeNo, String displayName, long orgId,
                               long positionId, String jobFamily, String jobLevel) {
        jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_employees (
                          company_id, employee_no, display_name, org_id, position_id, job_family, job_level, employment_status
                        ) VALUES (
                          :companyId, :employeeNo, :displayName, :orgId, :positionId, :jobFamily, :jobLevel, 'ACTIVE'
                        )
                        ON CONFLICT (company_id, employee_no) DO NOTHING
                        """)
                .param("companyId", companyId)
                .param("employeeNo", employeeNo)
                .param("displayName", displayName)
                .param("orgId", orgId)
                .param("positionId", positionId)
                .param("jobFamily", jobFamily)
                .param("jobLevel", jobLevel)
                .update();
    }

    public Optional<Long> findSupersedesId(long employeeId, long excludeBatchId) {
        return jdbcClient.sql("""
                        SELECT id FROM talent_svc.talent_official_evaluations
                        WHERE employee_id = :employeeId AND batch_id <> :batchId
                        ORDER BY approved_at DESC, id DESC LIMIT 1
                        """)
                .param("employeeId", employeeId)
                .param("batchId", excludeBatchId)
                .query(Long.class)
                .optional();
    }

    public void insertOfficialEvaluation(long companyId, long employeeId, long batchId, int batchRevision,
                                         String periodLabel, String performanceRating, String potentialLevel,
                                         String successorReadiness, String originalSnapshotJson, Long calibrationId,
                                         long approvedBy, Long supersedesId) {
        jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_official_evaluations (
                          company_id, employee_id, batch_id, batch_revision, period_label,
                          performance_rating, potential_level, successor_readiness,
                          original_snapshot, calibration_id, source_type, approved_by, approved_at, supersedes_id
                        ) VALUES (
                          :companyId, :employeeId, :batchId, :batchRevision, :periodLabel,
                          :performanceRating, :potentialLevel, :successorReadiness,
                          :originalSnapshot::jsonb, :calibrationId, 'INVENTORY_APPROVED', :approvedBy, now(), :supersedesId
                        )
                        ON CONFLICT (employee_id, batch_id) DO NOTHING
                        """)
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .param("batchId", batchId)
                .param("batchRevision", batchRevision)
                .param("periodLabel", periodLabel == null ? "" : periodLabel)
                .param("performanceRating", performanceRating == null ? "" : performanceRating)
                .param("potentialLevel", potentialLevel == null ? "" : potentialLevel)
                .param("successorReadiness", successorReadiness)
                .param("originalSnapshot", originalSnapshotJson == null || originalSnapshotJson.isBlank() ? "{}" : originalSnapshotJson)
                .param("calibrationId", calibrationId)
                .param("approvedBy", approvedBy)
                .param("supersedesId", supersedesId)
                .update();
    }

    public long countOfficialEvaluations(long batchId) {
        return jdbcClient.sql("SELECT count(*) FROM talent_svc.talent_official_evaluations WHERE batch_id = :batchId")
                .param("batchId", batchId)
                .query(Long.class)
                .single();
    }

    public record ProjectMatch(long rowId, Map<String,Object> incoming, String name, String type, String role,
                               String outcome, List<Object> tags, String verification,
                               LocalDate startDate, LocalDate endDate) {}

    private static final String PROJECT_FROM = """
            FROM talent_svc.talent_inventory_staging_rows s
            JOIN talent_svc.talent_employees e ON e.company_id=:company AND e.employee_no=
                COALESCE(NULLIF(trim(s.parsed_json->>'employee_no'),''),s.parsed_json->>'employeeNo',s.biz_key)
            JOIN talent_svc.talent_employee_projects p ON p.company_id=:company AND p.employee_id=e.id
                AND p.project_code=COALESCE(NULLIF(trim(s.parsed_json->>'project_code'),''),
                    NULLIF(trim(s.parsed_json->>'projectCode'),''),'PRJ-IMP-'||s.id)
            WHERE s.batch_id=:batch AND s.revision=:rev AND s.entity_type='PROJECT'
            """;

    public List<ProjectMatch> matchedProjects(long company, long batch, int rev) {
        return jdbcClient.sql("""
                SELECT s.id,s.parsed_json::text,p.project_name,p.project_type,p.role_in_project,
                       p.outcome_summary,p.skill_tags::text,p.verification_status,p.start_date,p.end_date
                """ + PROJECT_FROM + " ORDER BY p.id FOR UPDATE OF p")
                .param("company",company).param("batch",batch).param("rev",rev)
                .query((rs,i) -> new ProjectMatch(rs.getLong(1),parseMap(objectMapper,rs.getString(2)),
                        rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),
                        InventoryApprovalSupport.parseList(objectMapper,rs.getString(7)),rs.getString(8),
                        rs.getObject(9, LocalDate.class),rs.getObject(10, LocalDate.class))).list();
    }

    /** Called only after locking and comparing every matched row in the approval transaction. */
    public int verifyMatchedProjects(long company, long batch, int rev, long verifier) {
        return jdbcClient.sql("WITH matched AS (SELECT p.id " + PROJECT_FROM + """
                )
                UPDATE talent_svc.talent_employee_projects AS project
                SET verification_status='VERIFIED', verified_by=:verifier, updated_at=now()
                FROM matched
                WHERE project.id=matched.id AND project.company_id=:company
                  AND project.verification_status='UNVERIFIED'
                """)
                .param("company",company).param("batch",batch).param("rev",rev)
                .param("verifier",verifier).update();
    }

    public int recordProjectSources(long company, long batch, int rev) {
        return jdbcClient.sql("""
                INSERT INTO talent_svc.talent_project_import_sources(project_id,batch_id,revision,staging_row_id)
                SELECT p.id,s.batch_id,s.revision,s.id
                """ + PROJECT_FROM)
                .param("company",company).param("batch",batch).param("rev",rev).update();
    }

    public void insertProject(long companyId, long employeeId, String projectCode, String projectName,
                              String projectType, String roleInProject, LocalDate startDate, LocalDate endDate,
                              String outcomeSummary, String skillTagsJson,
                              long sourceBatchId, long verifiedBy) {
        jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_employee_projects (
                          company_id, employee_id, project_code, project_name, project_type, role_in_project,
                          start_date, end_date, outcome_summary, skill_tags, source_type, verification_status, source_batch_id, verified_by
                        ) VALUES (
                          :companyId, :employeeId, :projectCode, :projectName, :projectType, :roleInProject,
                          :startDate, :endDate, :outcomeSummary, :skillTags::jsonb, 'IMPORT', 'VERIFIED', :sourceBatchId, :verifiedBy
                        )
                        ON CONFLICT (company_id, employee_id, project_code) DO NOTHING
                        """)
                .param("companyId", companyId)
                .param("employeeId", employeeId)
                .param("projectCode", projectCode)
                .param("projectName", projectName)
                .param("projectType", projectType)
                .param("roleInProject", roleInProject)
                .param("startDate", startDate)
                .param("endDate", endDate)
                .param("outcomeSummary", outcomeSummary)
                .param("skillTags", skillTagsJson == null || skillTagsJson.isBlank() ? "[]" : skillTagsJson)
                .param("sourceBatchId", sourceBatchId)
                .param("verifiedBy", verifiedBy)
                .update();
    }

    public int casSubmitBatch(long batchId, long expectedVersion, long uid, String submitHash) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET status = 'PENDING_APPROVAL', submitted_by = :uid, submitted_at = now(),
                            submit_snapshot_hash = :submitHash, version = version + 1, updated_at = now()
                        WHERE id = :batchId AND version = :expectedVersion
                        """)
                .param("batchId", batchId)
                .param("expectedVersion", expectedVersion)
                .param("uid", uid)
                .param("submitHash", submitHash)
                .update();
    }

    public int casWithdrawBatch(long batchId, long expectedVersion) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET status = 'CALIBRATING', version = version + 1, updated_at = now()
                        WHERE id = :batchId AND version = :expectedVersion AND status = 'PENDING_APPROVAL'
                        """)
                .param("batchId", batchId)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public int casApproveBatch(long batchId, long expectedVersion, long uid) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET status = 'APPROVED', approved_by = :uid, approved_at = now(),
                            version = version + 1, updated_at = now()
                        WHERE id = :batchId AND version = :expectedVersion AND status = 'PENDING_APPROVAL'
                        """)
                .param("batchId", batchId)
                .param("expectedVersion", expectedVersion)
                .param("uid", uid)
                .update();
    }

    public int casRejectBatch(long batchId, long expectedVersion, String reason) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET status = 'REJECTED', reject_reason = :reason, version = version + 1, updated_at = now()
                        WHERE id = :batchId AND version = :expectedVersion AND status = 'PENDING_APPROVAL'
                        """)
                .param("batchId", batchId)
                .param("expectedVersion", expectedVersion)
                .param("reason", reason)
                .update();
    }

    public void insertApproval(long companyId, long batchId, int revision, String action,
                               String fromStatus, String toStatus, long operatorId, String roleSnapshotJson,
                               String comment, String snapshotHash) {
        jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_inventory_approvals (
                          company_id, batch_id, revision, action, from_status, to_status,
                          operator_id, operator_role_snapshot, comment, snapshot_hash
                        ) VALUES (
                          :companyId, :batchId, :revision, :action, :fromStatus, :toStatus,
                          :operatorId, :roleSnapshot::jsonb, :comment, :snapshotHash
                        )
                        """)
                .param("companyId", companyId)
                .param("batchId", batchId)
                .param("revision", revision)
                .param("action", action)
                .param("fromStatus", fromStatus)
                .param("toStatus", toStatus)
                .param("operatorId", operatorId)
                .param("roleSnapshot", roleSnapshotJson == null ? "[]" : roleSnapshotJson)
                .param("comment", comment)
                .param("snapshotHash", snapshotHash)
                .update();
    }

    public List<ApprovalRow> findApprovals(long batchId) {
        return jdbcClient.sql("""
                        SELECT a.id, a.revision, a.action, a.from_status, a.to_status,
                               a.operator_id, u.nickname AS operator_name, a.comment, a.created_at
                        FROM talent_svc.talent_inventory_approvals a
                        LEFT JOIN user_svc.users u ON u.id = a.operator_id
                        WHERE a.batch_id = :batchId
                        ORDER BY a.created_at ASC, a.id ASC
                        """)
                .param("batchId", batchId)
                .query((rs, rn) -> new ApprovalRow(
                        rs.getLong("id"),
                        rs.getInt("revision"),
                        rs.getString("action"),
                        rs.getString("from_status"),
                        rs.getString("to_status"),
                        rs.getLong("operator_id"),
                        rs.getString("operator_name"),
                        rs.getString("comment"),
                        rs.getObject("created_at")))
                .list();
    }

    public List<Long> findApproverUserIds(long companyId, long excludeUserId) {
        return jdbcClient.sql("""
                        SELECT DISTINCT user_id FROM talent_svc.talent_member_roles
                        WHERE company_id = :companyId AND enabled = TRUE
                          AND (role_code = 'REVIEWER' OR extra_permissions::text LIKE '%inv:approve%')
                          AND user_id <> :excludeUserId
                        """)
                .param("companyId", companyId)
                .param("excludeUserId", excludeUserId)
                .query(Long.class)
                .list();
    }
}
