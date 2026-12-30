package com.zhipinyuntu.talent.inventory.importing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.inventory.core.model.LevelInfo;
import com.zhipinyuntu.talent.inventory.core.model.OrgInfo;
import com.zhipinyuntu.talent.inventory.core.model.PositionInfo;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 盘点导入/查询/统计/导出数据访问层（只在本包维护，所有 SQL 显式带 talent_svc. 前缀）。
 */
@Repository
public class InventoryImportRepository {

    private static final TypeReference<List<Long>> LONG_LIST = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public InventoryImportRepository(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    // ==================================================================
    // 批次查询与创建
    // ==================================================================

    private static final String BATCH_SELECT = """
            SELECT b.id AS "id",
                   b.batch_no AS "batchNo",
                   b.title AS "title",
                   b.scope_org_id AS "scopeOrgId",
                   o.org_name AS "scopeOrgName",
                   b.period_label AS "periodLabel",
                   b.status AS "status",
                   b.current_revision AS "currentRevision",
                   b.kb_package_id AS "kbPackageId",
                   b.active_rule_config_id AS "activeRuleConfigId",
                   b.data_hash AS "dataHash",
                   b.submit_snapshot_hash AS "submitSnapshotHash",
                   b.submitted_by AS "submittedBy",
                   b.created_at::text AS "createdAt",
                   b.updated_at::text AS "updatedAt",
                   b.version AS "version",
                   (SELECT COUNT(*) FROM talent_svc.talent_inventory_staging_rows s
                     WHERE s.batch_id = b.id AND s.revision = b.current_revision AND s.entity_type = 'EMPLOYEE') AS "employeeRowCount",
                   (SELECT COUNT(*) FROM talent_svc.talent_inventory_issues i
                     WHERE i.batch_id = b.id AND i.revision = b.current_revision AND i.severity = 'BLOCKER') AS "blockerCount",
                   (SELECT COUNT(*) FROM talent_svc.talent_inventory_issues i
                     WHERE i.batch_id = b.id AND i.revision = b.current_revision AND i.severity = 'WARNING') AS "warningCount",
                   (SELECT COUNT(*) FROM talent_svc.talent_inventory_issues i
                     WHERE i.batch_id = b.id AND i.revision = b.current_revision AND i.severity = 'WARNING' AND i.status = 'OPEN') AS "openWarningCount"
              FROM talent_svc.talent_inventory_batches b
              LEFT JOIN talent_svc.talent_orgs o ON o.id = b.scope_org_id
            """;

    public PageResult<Map<String, Object>> findBatchPage(long companyId, TalentContext ctx, String status,
                                                         String keyword, int page, int pageSize) {
        int p = PageResult.clampPage(page);
        int ps = PageResult.clampPageSize(pageSize, 20);
        StringBuilder where = new StringBuilder(" WHERE b.company_id = :companyId");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("companyId", companyId);
        if (!ctx.allCompanyScope()) {
            if (ctx.orgIds().isEmpty()) {
                return PageResult.of(0, p, ps, List.of());
            }
            where.append(" AND b.scope_org_id IS NOT NULL AND b.scope_org_id IN (:scopeOrgIds)");
            params.put("scopeOrgIds", ctx.orgIds());
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND b.status = :status");
            params.put("status", status.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (b.title ILIKE :kw OR b.batch_no ILIKE :kw OR b.period_label ILIKE :kw)");
            params.put("kw", "%" + keyword.trim() + "%");
        }
        Long total = jdbc.sql("SELECT COUNT(*) FROM talent_svc.talent_inventory_batches b" + where)
                .params(params).query(Long.class).single();
        params.put("limit", ps);
        params.put("offset", (p - 1) * ps);
        List<Map<String, Object>> items = jdbc.sql(BATCH_SELECT + where + " ORDER BY b.id DESC LIMIT :limit OFFSET :offset")
                .params(params).query().listOfRows();
        normalizeBatchRowNumbers(items);
        return PageResult.of(total == null ? 0 : total, p, ps, items);
    }

    public Map<String, Object> findBatch(long companyId, long batchId) {
        List<Map<String, Object>> rows = jdbc.sql(BATCH_SELECT + " WHERE b.company_id = :companyId AND b.id = :id")
                .param("companyId", companyId).param("id", batchId).query().listOfRows();
        normalizeBatchRowNumbers(rows);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> lockBatch(long companyId, long batchId) {
        List<Map<String, Object>> rows = jdbc.sql("""
                        SELECT id AS "id", company_id AS "companyId", batch_no AS "batchNo", title AS "title",
                               scope_org_id AS "scopeOrgId", period_label AS "periodLabel", status AS "status",
                               current_revision AS "currentRevision", kb_package_id AS "kbPackageId",
                               active_rule_config_id AS "activeRuleConfigId", version AS "version"
                          FROM talent_svc.talent_inventory_batches
                         WHERE company_id = :companyId AND id = :id
                         FOR UPDATE
                        """)
                .param("companyId", companyId).param("id", batchId).query().listOfRows();
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static void normalizeBatchRowNumbers(List<Map<String, Object>> rows) {
        for (Map<String, Object> r : rows) {
            for (String k : List.of("id", "scopeOrgId", "kbPackageId", "activeRuleConfigId", "submittedBy", "version")) {
                if (r.get(k) instanceof Number n) {
                    if ("version".equals(k)) {
                        r.put(k, n.longValue());
                    } else {
                        r.put(k, n.longValue());
                    }
                }
            }
            for (String k : List.of("currentRevision", "employeeRowCount", "blockerCount", "warningCount", "openWarningCount")) {
                if (r.get(k) instanceof Number n) {
                    r.put(k, n.intValue());
                }
            }
        }
    }

    public Long findDefaultPublishedKbId(long companyId) {
        Long id = jdbc.sql("""
                        SELECT id FROM talent_svc.talent_kb_packages
                         WHERE company_id = :companyId AND is_default = TRUE AND status = 'PUBLISHED'
                         ORDER BY version_no DESC, id DESC LIMIT 1
                        """)
                .param("companyId", companyId).query(Long.class).optional().orElse(null);
        if (id != null) {
            return id;
        }
        return jdbc.sql("""
                        SELECT id FROM talent_svc.talent_kb_packages
                         WHERE company_id = :companyId AND status = 'PUBLISHED'
                         ORDER BY version_no DESC, id DESC LIMIT 1
                        """)
                .param("companyId", companyId).query(Long.class).optional().orElse(null);
    }

    public Map<String, Object> findActiveRuleConfig(long companyId) {
        List<Map<String, Object>> rows = jdbc.sql("""
                        SELECT id AS "id", version_no AS "versionNo", config_json::text AS "configJson"
                          FROM talent_svc.talent_rule_configs
                         WHERE company_id = :companyId AND rule_set = 'INVENTORY'
                           AND status = 'PUBLISHED' AND is_active = TRUE
                         ORDER BY version_no DESC LIMIT 1
                        """)
                .param("companyId", companyId).query().listOfRows();
        return rows.isEmpty() ? null : rows.get(0);
    }

    public String findRuleConfigJson(long ruleConfigId) {
        return jdbc.sql("SELECT config_json::text FROM talent_svc.talent_rule_configs WHERE id = :id")
                .param("id", ruleConfigId).query(String.class).optional().orElse(null);
    }

    public boolean batchNoExists(long companyId, String batchNo) {
        Long c = jdbc.sql("SELECT COUNT(*) FROM talent_svc.talent_inventory_batches WHERE company_id = :companyId AND batch_no = :batchNo")
                .param("companyId", companyId).param("batchNo", batchNo).query(Long.class).single();
        return c != null && c > 0;
    }

    public long insertBatch(long companyId, String batchNo, String title, Long scopeOrgId, String periodLabel,
                            long kbPackageId, long ruleConfigId, long createdBy) {
        return jdbc.sql("""
                        INSERT INTO talent_svc.talent_inventory_batches
                          (company_id, batch_no, title, scope_org_id, period_label, status, current_revision,
                           kb_package_id, active_rule_config_id, created_by, version)
                        VALUES (:companyId, :batchNo, :title, :scopeOrgId, :periodLabel, 'DRAFT_IMPORT', 0,
                                :kbPackageId, :ruleConfigId, :createdBy, 0)
                        RETURNING id
                        """)
                .param("companyId", companyId)
                .param("batchNo", batchNo)
                .param("title", title)
                .param("scopeOrgId", scopeOrgId, Types.BIGINT)
                .param("periodLabel", periodLabel)
                .param("kbPackageId", kbPackageId)
                .param("ruleConfigId", ruleConfigId)
                .param("createdBy", createdBy)
                .query(Long.class).single();
    }

    public boolean orgExists(long companyId, long orgId) {
        Long c = jdbc.sql("SELECT COUNT(*) FROM talent_svc.talent_orgs WHERE company_id = :companyId AND id = :id")
                .param("companyId", companyId).param("id", orgId).query(Long.class).single();
        return c != null && c > 0;
    }

    public int updateBatchAfterImport(long batchId, long oldVersion, int newRevision, String status,
                                      String dataHash, String statsJson, String ruleSummaryJson) {
        return jdbc.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                           SET current_revision = :newRevision,
                               status = :status,
                               data_hash = :dataHash,
                               stats_snapshot = CAST(:statsJson AS jsonb),
                               rule_summary_json = CAST(:ruleSummaryJson AS jsonb),
                               version = version + 1,
                               updated_at = now()
                         WHERE id = :batchId AND version = :oldVersion
                        """)
                .param("newRevision", newRevision)
                .param("status", status)
                .param("dataHash", dataHash, Types.VARCHAR)
                .param("statsJson", statsJson, Types.VARCHAR)
                .param("ruleSummaryJson", ruleSummaryJson, Types.VARCHAR)
                .param("batchId", batchId)
                .param("oldVersion", oldVersion)
                .update();
    }

    public int updateBatchAfterValidate(long batchId, long oldVersion, String dataHash, String statsJson,
                                        String ruleSummaryJson) {
        return jdbc.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                           SET data_hash = :dataHash,
                               stats_snapshot = CAST(:statsJson AS jsonb),
                               rule_summary_json = CAST(:ruleSummaryJson AS jsonb),
                               version = version + 1,
                               updated_at = now()
                         WHERE id = :batchId AND version = :oldVersion
                        """)
                .param("dataHash", dataHash, Types.VARCHAR)
                .param("statsJson", statsJson, Types.VARCHAR)
                .param("ruleSummaryJson", ruleSummaryJson, Types.VARCHAR)
                .param("batchId", batchId)
                .param("oldVersion", oldVersion)
                .update();
    }

    public int touchBatchVersion(long batchId, long oldVersion) {
        return jdbc.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                           SET version = version + 1, updated_at = now()
                         WHERE id = :batchId AND version = :oldVersion
                        """)
                .param("batchId", batchId).param("oldVersion", oldVersion).update();
    }

    // ==================================================================
    // 样包参考数据补齐（仅样包导入调用）
    // ==================================================================

    public void ensureSampleOrg(long companyId, String orgCode, String orgName, int orgLevel) {
        jdbc.sql("""
                        INSERT INTO talent_svc.talent_orgs (company_id, org_code, org_name, parent_id, org_level, enabled)
                        VALUES (:companyId, :orgCode, :orgName, NULL, :orgLevel, TRUE)
                        ON CONFLICT (company_id, org_code) DO NOTHING
                        """)
                .param("companyId", companyId).param("orgCode", orgCode)
                .param("orgName", orgName).param("orgLevel", orgLevel).update();
    }

    public void ensureSamplePosition(long companyId, String positionCode, String positionName, String orgCode,
                                     String jobFamily, boolean keyPosition, int minSuccessors) {
        jdbc.sql("""
                        INSERT INTO talent_svc.talent_positions
                          (company_id, position_code, position_name, org_id, job_family, is_key_position, min_successors, enabled)
                        VALUES (:companyId, :positionCode, :positionName,
                                (SELECT id FROM talent_svc.talent_orgs WHERE company_id = :companyId AND org_code = :orgCode LIMIT 1),
                                :jobFamily, :keyPosition, :minSuccessors, TRUE)
                        ON CONFLICT (company_id, position_code) DO NOTHING
                        """)
                .param("companyId", companyId)
                .param("positionCode", positionCode)
                .param("positionName", positionName)
                .param("orgCode", orgCode)
                .param("jobFamily", jobFamily)
                .param("keyPosition", keyPosition)
                .param("minSuccessors", minSuccessors)
                .update();
    }

    // ==================================================================
    // 参考主数据
    // ==================================================================

    public List<OrgInfo> loadOrgs(long companyId) {
        return jdbc.sql("SELECT id, org_code, org_name, parent_id FROM talent_svc.talent_orgs WHERE company_id = :companyId ORDER BY id")
                .param("companyId", companyId)
                .query((rs, i) -> new OrgInfo(rs.getLong("id"), rs.getString("org_code"), rs.getString("org_name"),
                        (Long) rs.getObject("parent_id")))
                .list();
    }

    public List<PositionInfo> loadPositions(long companyId) {
        return jdbc.sql("SELECT id, position_code, position_name, org_id, job_family, is_key_position, min_successors FROM talent_svc.talent_positions WHERE company_id = :companyId ORDER BY id")
                .param("companyId", companyId)
                .query((rs, i) -> new PositionInfo(rs.getLong("id"), rs.getString("position_code"),
                        rs.getString("position_name"), (Long) rs.getObject("org_id"), rs.getString("job_family"),
                        rs.getBoolean("is_key_position"), rs.getInt("min_successors")))
                .list();
    }

    public List<LevelInfo> loadLevels(long companyId) {
        return jdbc.sql("SELECT job_family, level_code, level_name, level_rank FROM talent_svc.talent_job_levels WHERE company_id = :companyId ORDER BY job_family, level_rank")
                .param("companyId", companyId)
                .query((rs, i) -> new LevelInfo(rs.getString("job_family"), rs.getString("level_code"),
                        rs.getString("level_name"), rs.getInt("level_rank")))
                .list();
    }

    public Set<String> findOrgCodesByIds(long companyId, List<Long> orgIds) {
        if (orgIds == null || orgIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("SELECT org_code FROM talent_svc.talent_orgs WHERE company_id = :companyId AND id IN (:ids)")
                .param("companyId", companyId).param("ids", orgIds).query(String.class).list());
    }

    // ==================================================================
    // 文件与暂存行
    // ==================================================================

    public long insertFile(long companyId, long batchId, int revision, String fileRole, String samplePackageCode,
                           String fileName, String s3Key, String fileHash, long fileSize, String encoding,
                           String sheetNamesJson, String rowCountsJson, String ignoredColumnsJson, long uploadedBy) {
        return jdbc.sql("""
                        INSERT INTO talent_svc.talent_inventory_files
                          (company_id, batch_id, revision, file_role, sample_package_code, file_name, s3_key,
                           file_hash, file_size, encoding, sheet_names, row_counts, ignored_sensitive_columns, uploaded_by)
                        VALUES (:companyId, :batchId, :revision, :fileRole, :samplePackageCode, :fileName, :s3Key,
                                :fileHash, :fileSize, :encoding, CAST(:sheetNames AS jsonb), CAST(:rowCounts AS jsonb),
                                CAST(:ignoredCols AS jsonb), :uploadedBy)
                        RETURNING id
                        """)
                .param("companyId", companyId)
                .param("batchId", batchId)
                .param("revision", revision)
                .param("fileRole", fileRole)
                .param("samplePackageCode", samplePackageCode, Types.VARCHAR)
                .param("fileName", fileName)
                .param("s3Key", s3Key)
                .param("fileHash", fileHash)
                .param("fileSize", Math.max(1L, fileSize))
                .param("encoding", encoding, Types.VARCHAR)
                .param("sheetNames", sheetNamesJson, Types.VARCHAR)
                .param("rowCounts", rowCountsJson, Types.VARCHAR)
                .param("ignoredCols", ignoredColumnsJson, Types.VARCHAR)
                .param("uploadedBy", uploadedBy)
                .query(Long.class).single();
    }

    public record StagingInsert(long sourceFileId, String entityType, String sheetName, int rowIndex,
                                String bizKey, String rawJson, String parsedJson) {
    }

    public List<Long> insertStagingRows(long batchId, int revision, List<StagingInsert> rows) {
        List<Long> ids = new ArrayList<>();
        if (rows == null || rows.isEmpty()) {
            return ids;
        }
        int chunkSize = 200;
        for (int start = 0; start < rows.size(); start += chunkSize) {
            List<StagingInsert> chunk = rows.subList(start, Math.min(rows.size(), start + chunkSize));
            StringBuilder sql = new StringBuilder("""
                    INSERT INTO talent_svc.talent_inventory_staging_rows
                      (batch_id, revision, source_file_id, entity_type, sheet_name, row_index, biz_key, raw_json, parsed_json)
                    VALUES
                    """);
            Map<String, Object> params = new LinkedHashMap<>();
            for (int i = 0; i < chunk.size(); i++) {
                StagingInsert r = chunk.get(i);
                if (i > 0) {
                    sql.append(',');
                }
                sql.append("(:b, :rev, :f").append(i).append(", :et").append(i).append(", :sn").append(i)
                        .append(", :ri").append(i).append(", :bk").append(i).append(", CAST(:raw").append(i)
                        .append(" AS jsonb), CAST(:parsed").append(i).append(" AS jsonb))");
                params.put("f" + i, r.sourceFileId());
                params.put("et" + i, r.entityType());
                params.put("sn" + i, r.sheetName());
                params.put("ri" + i, r.rowIndex());
                params.put("bk" + i, truncate(r.bizKey(), 64));
                params.put("raw" + i, r.rawJson());
                params.put("parsed" + i, r.parsedJson());
            }
            params.put("b", batchId);
            params.put("rev", revision);
            sql.append(" RETURNING id");
            ids.addAll(jdbc.sql(sql.toString()).params(params).query(Long.class).list());
        }
        return ids;
    }

    /**
     * 返回当前修订版暂存行定位信息（id + 业务定位键），用于规则问题关联 staging_row_id。
     */
    public List<Map<String, Object>> findStagingRefs(long batchId, int revision) {
        return jdbc.sql("""
                        SELECT id AS "id", entity_type AS "entityType", sheet_name AS "sheetName",
                               row_index AS "rowIndex", biz_key AS "bizKey"
                          FROM talent_svc.talent_inventory_staging_rows
                         WHERE batch_id = :batchId AND revision = :revision
                         ORDER BY id
                        """)
                .param("batchId", batchId).param("revision", revision).query().listOfRows();
    }

    public List<RawRowRecord> loadRawRows(long batchId, int revision, Collection<String> entityTypes) {
        StringBuilder sql = new StringBuilder("""
                SELECT entity_type, sheet_name, row_index, biz_key,
                       raw_json::text AS raw_json, parsed_json::text AS parsed_json
                  FROM talent_svc.talent_inventory_staging_rows
                 WHERE batch_id = :batchId AND revision = :revision
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("batchId", batchId);
        params.put("revision", revision);
        if (entityTypes != null && !entityTypes.isEmpty()) {
            sql.append(" AND entity_type IN (:entityTypes)");
            params.put("entityTypes", entityTypes);
        }
        sql.append(" ORDER BY id");
        List<Map<String, Object>> rows = jdbc.sql(sql.toString()).params(params).query().listOfRows();
        List<RawRowRecord> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, String> rawMap = new LinkedHashMap<>();
            Map<String, Object> rawObj = readMap((String) row.get("raw_json"));
            for (Map.Entry<String, Object> e : rawObj.entrySet()) {
                rawMap.put(e.getKey(), e.getValue() == null ? null : String.valueOf(e.getValue()));
            }
            Map<String, Object> parsedMap = readMap((String) row.get("parsed_json"));
            int rowIndex = row.get("row_index") instanceof Number n ? n.intValue() : 0;
            out.add(new RawRowRecord((String) row.get("entity_type"), (String) row.get("sheet_name"), rowIndex,
                    (String) row.get("biz_key"), rawMap, parsedMap));
        }
        return out;
    }

    public PageResult<Map<String, Object>> findStagingPage(long companyId, long batchId, int revision, String entityType,
                                                           String keyword, boolean allScope, List<Long> orgIds,
                                                           int page, int pageSize) {
        int p = PageResult.clampPage(page);
        int ps = PageResult.clampPageSize(pageSize, 20);
        StringBuilder from = new StringBuilder("""
                FROM talent_svc.talent_inventory_staging_rows s
                LEFT JOIN talent_svc.talent_orgs o
                  ON o.company_id = :companyId AND o.org_code = (s.parsed_json ->> 'org_code')
                WHERE s.batch_id = :batchId AND s.revision = :revision
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("companyId", companyId);
        params.put("batchId", batchId);
        params.put("revision", revision);
        if (entityType != null && !entityType.isBlank()) {
            from.append(" AND s.entity_type = :entityType");
            params.put("entityType", entityType.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            from.append(" AND (s.biz_key ILIKE :kw OR s.raw_json::text ILIKE :kw)");
            params.put("kw", "%" + keyword.trim() + "%");
        }
        if (!allScope) {
            if (orgIds == null || orgIds.isEmpty()) {
                return PageResult.of(0, p, ps, List.of());
            }
            from.append(" AND o.id IN (:orgIds)");
            params.put("orgIds", orgIds);
        }
        Long total = jdbc.sql("SELECT COUNT(*) " + from).params(params).query(Long.class).single();
        params.put("limit", ps);
        params.put("offset", (p - 1) * ps);
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT s.id AS "id", s.entity_type AS "entityType", s.sheet_name AS "sheetName",
                       s.row_index AS "rowIndex", s.biz_key AS "bizKey",
                       s.raw_json::text AS raw_json, s.parsed_json::text AS parsed_json,
                       (SELECT COUNT(*) FROM talent_svc.talent_inventory_issues i
                         WHERE i.batch_id = s.batch_id AND i.revision = s.revision AND i.staging_row_id = s.id) AS "relatedIssueCount"
                """ + from + " ORDER BY s.id LIMIT :limit OFFSET :offset")
                .params(params).query().listOfRows();
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", ((Number) r.get("id")).longValue());
            item.put("entityType", r.get("entityType"));
            item.put("sheetName", r.get("sheetName"));
            item.put("rowIndex", r.get("rowIndex") instanceof Number n ? n.intValue() : 0);
            item.put("bizKey", r.get("bizKey"));
            item.put("rawJson", readMap((String) r.get("raw_json")));
            item.put("parsedJson", readMap((String) r.get("parsed_json")));
            item.put("relatedIssueCount", r.get("relatedIssueCount") instanceof Number n ? n.intValue() : 0);
            items.add(item);
        }
        return PageResult.of(total == null ? 0 : total, p, ps, items);
    }

    // ==================================================================
    // 规则问题
    // ==================================================================

    public record IssueInsert(String ruleCode, String severity, String category, String entityType,
                              Long stagingRowId, String relatedRowIdsJson, Long groupStagingId, Integer groupSize,
                              String sheetName, Integer rowIndex,
                              String bizKey, Long orgId, String fieldName, String rawValue, String expectedDesc,
                              BigDecimal metricValue, BigDecimal compareValue, String detail, String status,
                              String fingerprint, Long handledBy, String handleNote, String handledAt) {
    }

    public void deleteIssuesForRevision(long companyId, long batchId, int revision) {
        jdbc.sql("DELETE FROM talent_svc.talent_inventory_issues WHERE company_id = :companyId AND batch_id = :batchId AND revision = :revision")
                .param("companyId", companyId).param("batchId", batchId).param("revision", revision).update();
    }

    public void insertIssues(long companyId, long batchId, int revision, long ruleConfigId, List<IssueInsert> issues) {
        if (issues == null || issues.isEmpty()) {
            return;
        }
        int chunkSize = 150;
        for (int start = 0; start < issues.size(); start += chunkSize) {
            List<IssueInsert> chunk = issues.subList(start, Math.min(issues.size(), start + chunkSize));
            StringBuilder sql = new StringBuilder("""
                    INSERT INTO talent_svc.talent_inventory_issues
                      (company_id, batch_id, revision, rule_config_id, rule_code, severity, category, entity_type,
                       staging_row_id, related_row_ids, group_staging_id, group_size, sheet_name, row_index, biz_key, org_id, field_name,
                       raw_value, expected_desc, metric_value, compare_value, detail, status, fingerprint,
                       handled_by, handle_note, handled_at)
                    VALUES
                    """);
            Map<String, Object> params = new LinkedHashMap<>();
            for (int i = 0; i < chunk.size(); i++) {
                IssueInsert r = chunk.get(i);
                if (i > 0) {
                    sql.append(',');
                }
                sql.append("(:c, :b, :rev, :rc, :rcd").append(i).append(", :sev").append(i).append(", :cat").append(i)
                        .append(", :et").append(i).append(", :srid").append(i).append(", CAST(:rel").append(i)
                        .append(" AS jsonb), :gid").append(i).append(", :gs").append(i).append(", :sn").append(i).append(", :ri").append(i).append(", :bk").append(i)
                        .append(", :oid").append(i).append(", :fn").append(i).append(", :rv").append(i)
                        .append(", :ed").append(i).append(", :mv").append(i).append(", :cv").append(i)
                        .append(", :det").append(i).append(", :st").append(i).append(", :fp").append(i)
                        .append(", :hb").append(i).append(", :hn").append(i).append(", CAST(:ha").append(i)
                        .append(" AS timestamptz))");
                params.put("rcd" + i, truncate(r.ruleCode(), 40));
                params.put("sev" + i, r.severity());
                params.put("cat" + i, r.category());
                params.put("et" + i, truncate(r.entityType(), 24));
                params.put("srid" + i, r.stagingRowId());
                params.put("gid" + i, r.groupStagingId());
                params.put("gs" + i, r.groupSize());
                params.put("rel" + i, r.relatedRowIdsJson() == null ? "[]" : r.relatedRowIdsJson());
                params.put("sn" + i, truncate(r.sheetName(), 80));
                params.put("ri" + i, r.rowIndex());
                params.put("bk" + i, truncate(r.bizKey(), 64));
                params.put("oid" + i, r.orgId());
                params.put("fn" + i, truncate(r.fieldName(), 40));
                params.put("rv" + i, r.rawValue());
                params.put("ed" + i, truncate(r.expectedDesc(), 300));
                params.put("mv" + i, r.metricValue());
                params.put("cv" + i, r.compareValue());
                params.put("det" + i, r.detail() == null ? "" : truncate(r.detail(), 500));
                params.put("st" + i, r.status());
                params.put("fp" + i, r.fingerprint());
                params.put("hb" + i, r.handledBy());
                params.put("hn" + i, truncate(r.handleNote(), 500));
                params.put("ha" + i, r.handledAt());
            }
            params.put("c", companyId);
            params.put("b", batchId);
            params.put("rev", revision);
            params.put("rc", ruleConfigId);
            jdbc.sql(sql.toString()).params(params).update();
        }
    }

    private static final String ISSUE_SELECT = """
            SELECT id AS "id", rule_code AS "ruleCode", severity AS "severity", category AS "category",
                   entity_type AS "entityType", staging_row_id AS "stagingRowId",
                   group_size AS "groupSize", related_row_ids::text AS related_row_ids_text,
                   sheet_name AS "sheetName", row_index AS "rowIndex", biz_key AS "bizKey",
                   org_id AS "orgId", field_name AS "fieldName", raw_value AS "rawValue",
                   expected_desc AS "expectedDesc", metric_value AS "metricValue", compare_value AS "compareValue",
                   detail AS "detail", status AS "status", fingerprint AS "fingerprint",
                   handled_by AS "handledBy", handle_note AS "handleNote", handled_at::text AS "handledAt"
              FROM talent_svc.talent_inventory_issues i
            """;

    public Map<String,Object> relatedRows(long companyId, long batchId, long issueId, int revision,
                                           int page, int pageSize, boolean allScope, List<Long> orgIds) {
        Map<String,Object> params = new LinkedHashMap<>(Map.of("companyId",companyId, "batchId",batchId,
                "issueId",issueId,"revision",revision));
        String org = allScope ? "" : " AND i.org_id IN (:orgIds)";
        if (!allScope) params.put("orgIds",orgIds);
        var source = jdbc.sql("""
                SELECT i.group_staging_id AS gid, i.related_row_ids::text AS legacy
                FROM talent_svc.talent_inventory_issues i
                WHERE i.company_id=:companyId AND i.batch_id=:batchId AND i.revision=:revision
                AND i.id=:issueId AND i.rule_code='R02_DUPLICATE_KEY'
                """ + org).params(params).query().listOfRows();
        if (source.isEmpty()) return null;
        Map<String,Object> row = source.get(0);
        params.remove("issueId");
        String filter;
        if (row.get("gid") != null) {
            filter = " AND i.group_staging_id=:groupId";
            params.put("groupId",row.get("gid"));
        } else {
            var legacy = parseLongList((String)row.get("legacy"));
            if (legacy.isEmpty()) return null;
            filter = " AND i.staging_row_id IN (:legacy)";
            params.put("legacy",legacy);
        }
        String from = """
                FROM talent_svc.talent_inventory_issues i
                WHERE i.company_id=:companyId AND i.batch_id=:batchId AND i.revision=:revision
                  AND i.rule_code='R02_DUPLICATE_KEY'
                  AND i.revision=(SELECT current_revision FROM talent_svc.talent_inventory_batches
                                  WHERE company_id=:companyId AND id=:batchId)
                """ + filter + org;
        Long total = jdbc.sql("SELECT count(*) " + from).params(params).query(Long.class).single();
        if (total == null || total == 0) return null;
        params.put("offset", (page - 1L) * pageSize);
        params.put("limit",pageSize);
        var rows = jdbc.sql("""
                SELECT i.staging_row_id AS "stagingRowId",i.sheet_name AS "sheetName",i.row_index AS "rowIndex"
                """ + from + " ORDER BY i.staging_row_id LIMIT :limit OFFSET :offset")
                .params(params).query().listOfRows();
        return Map.of("revision",revision, "total",total,"items",rows);
    }

    public PageResult<Map<String, Object>> findIssuePage(long batchId, int revision, Map<String, String> filters,
                                                         boolean allScope, List<Long> orgIds, int page, int pageSize) {
        int p = PageResult.clampPage(page);
        int ps = PageResult.clampPageSize(pageSize, 20);
        if (!allScope && (orgIds == null || orgIds.isEmpty())) {
            return PageResult.of(0, p, ps, List.of());
        }
        StringBuilder where = new StringBuilder(" WHERE batch_id = :batchId AND revision = :revision");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("batchId", batchId);
        params.put("revision", revision);
        appendIssueFilters(where, params, filters);
        if (!allScope) {
            where.append(" AND org_id IN (:orgIds)");
            params.put("orgIds", orgIds);
        }
        Long total = jdbc.sql("SELECT COUNT(*) FROM talent_svc.talent_inventory_issues" + where)
                .params(params).query(Long.class).single();
        params.put("limit", ps);
        params.put("offset", (p - 1) * ps);
        List<Map<String, Object>> rows = jdbc.sql(ISSUE_SELECT + where + " ORDER BY id LIMIT :limit OFFSET :offset")
                .params(params).query().listOfRows();
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            items.add(toIssueItem(r, allScope));
        }
        return PageResult.of(total == null ? 0 : total, p, ps, items);
    }

    public List<Map<String, Object>> findIssueRows(long batchId, int revision, boolean allScope, List<Long> orgIds) {
        if (!allScope && (orgIds == null || orgIds.isEmpty())) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder(ISSUE_SELECT + " WHERE batch_id = :batchId AND revision = :revision");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("batchId", batchId);
        params.put("revision", revision);
        if (!allScope) {
            sql.append(" AND org_id IN (:orgIds)");
            params.put("orgIds", orgIds);
        }
        sql.append(" ORDER BY id");
        List<Map<String, Object>> rows = jdbc.sql(sql.toString()).params(params).query().listOfRows();
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(toIssueItem(r, allScope));
        }
        return out;
    }

    /**
     * 供 validate 保留 ACK 状态读取原始行（含 handledBy/handleNote/handledAt/fingerprint）。
     */
    public List<Map<String, Object>> findRawIssues(long batchId, int revision) {
        return jdbc.sql(ISSUE_SELECT + " WHERE batch_id = :batchId AND revision = :revision ORDER BY id")
                .param("batchId", batchId).param("revision", revision).query().listOfRows();
    }

    public Map<String, Object> findIssueRow(long companyId, long batchId, long issueId) {
        List<Map<String, Object>> rows = jdbc.sql("""
                        SELECT i.id, i.batch_id, i.revision, i.org_id, i.severity, i.status, i.fingerprint,
                               i.handled_by, i.handle_note, i.handled_at::text AS handled_at
                          FROM talent_svc.talent_inventory_issues i
                         WHERE i.batch_id = :batchId AND i.id = :issueId
                        """)
                .param("batchId", batchId).param("issueId", issueId).query().listOfRows();
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> findIssueItemById(long issueId, boolean allScope) {
        List<Map<String, Object>> rows = jdbc.sql(ISSUE_SELECT + " WHERE id = :id")
                .param("id", issueId).query().listOfRows();
        return rows.isEmpty() ? null : toIssueItem(rows.get(0), allScope);
    }

    public int updateIssueAck(long issueId, long userId, String handleNote) {
        return jdbc.sql("""
                        UPDATE talent_svc.talent_inventory_issues
                           SET status = 'ACKNOWLEDGED', handled_by = :userId, handle_note = :handleNote,
                               handled_at = now(), updated_at = now()
                         WHERE id = :issueId
                        """)
                .param("userId", userId).param("handleNote", handleNote).param("issueId", issueId).update();
    }

    private static void appendIssueFilters(StringBuilder where, Map<String, Object> params, Map<String, String> filters) {
        if (filters == null) {
            return;
        }
        String severity = filters.get("severity");
        if (severity != null && !severity.isBlank()) {
            where.append(" AND severity = :severity");
            params.put("severity", severity.trim());
        }
        String ruleCode = filters.get("ruleCode");
        if (ruleCode != null && !ruleCode.isBlank()) {
            where.append(" AND rule_code = :ruleCode");
            params.put("ruleCode", ruleCode.trim());
        }
        String status = filters.get("status");
        if (status != null && !status.isBlank()) {
            where.append(" AND status = :status");
            params.put("status", status.trim());
        }
        String category = filters.get("category");
        if (category != null && !category.isBlank()) {
            where.append(" AND category = :category");
            params.put("category", category.trim());
        }
    }

    private Map<String, Object> toIssueItem(Map<String, Object> r, boolean allScope) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", ((Number) r.get("id")).longValue());
        m.put("ruleCode", r.get("ruleCode"));
        m.put("ruleName", ruleName((String) r.get("ruleCode")));
        m.put("severity", r.get("severity"));
        m.put("category", r.get("category"));
        m.put("sheetName", r.get("sheetName"));
        m.put("rowIndex", r.get("rowIndex") == null ? null : ((Number) r.get("rowIndex")).intValue());
        m.put("bizKey", r.get("bizKey"));
        m.put("fieldName", r.get("fieldName"));
        m.put("rawValue", r.get("rawValue"));
        m.put("expectedDesc", r.get("expectedDesc"));
        m.put("metricValue", r.get("metricValue"));
        m.put("compareValue", r.get("compareValue"));
        m.put("detail", r.get("detail"));
        m.put("status", r.get("status"));
        Object relObj = r.get("relatedRowIds");
        if (relObj == null) {
            String relText = (String) r.get("related_row_ids_text");
            m.put("relatedRowIds", parseLongList(relText));
        } else {
            m.put("relatedRowIds", relObj);
        }
        int inline = m.get("relatedRowIds") instanceof List<?> l ? l.size() : 0;
        int size = r.get("groupSize") instanceof Number count ? count.intValue() : inline;
        m.put("relatedCount", size);
        m.put("relatedTruncated", size > inline);
        if (!allScope && size > 0 && "R02_DUPLICATE_KEY".equals(r.get("ruleCode"))) {
            // Resolve even small groups through the scoped query to avoid exposing other departments' IDs.
            m.put("relatedRowIds", List.of());
            m.put("relatedCount", null);
            m.put("relatedTruncated", true);
        }
        m.put("stagingRowId", r.get("stagingRowId") == null ? null : ((Number) r.get("stagingRowId")).longValue());
        return m;
    }

    public List<Long> parseLongList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Long> list = objectMapper.readValue(json, LONG_LIST);
            return list == null ? List.of() : list;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> m = objectMapper.readValue(json, MAP_TYPE);
            return m == null ? new LinkedHashMap<>() : m;
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    static String truncate(String s, int max) {
        return s == null ? null : s.substring(0, Math.min(s.length(), max));
    }

    public static String ruleName(String ruleCode) {
        if (ruleCode == null) {
            return null;
        }
        return switch (ruleCode) {
            case "R01_REQUIRED_MISSING" -> "必填字段缺失";
            case "R02_DUPLICATE_KEY" -> "关键标识重复";
            case "R03_TYPE_OR_ENUM_INVALID" -> "字段格式或枚举值无效";
            case "R04_ORPHAN_REFERENCE" -> "组织/岗位/员工引用不存在";
            case "R05_REPORTED_HEADCOUNT_MISMATCH" -> "岗位上报人数与底表不一致";
            case "R06_TOTAL_HEADCOUNT_MISMATCH" -> "总人数上报与底表不一致";
            case "R07_RATIO_OUT_OF_RANGE" -> "高潜/高绩效占比超参考区间";
            case "R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH" -> "占比加总或自报比例不一致";
            case "R09_KEY_POSITION_SUCCESSOR_GAP" -> "关键岗位后备人数不足";
            case "R10_PIPELINE_STRUCTURE_GAP" -> "人才梯队结构断层或倒挂";
            case "R11_LOGIC_CONFLICT" -> "后备推荐逻辑冲突";
            case "R12_SCOPE_VIOLATION" -> "超出管辖部门范围";
            default -> ruleCode;
        };
    }

    // ==================================================================
    // 校准与正式评价
    // ==================================================================

    public List<Map<String, Object>> findCalibrations(long companyId, long batchId, int revision) {
        return jdbc.sql("""
                        SELECT employee_row_key AS "employeeRowKey",
                               proposed_perf AS "proposedPerf",
                               proposed_potential AS "proposedPotential",
                               proposed_readiness AS "proposedReadiness"
                          FROM talent_svc.talent_inventory_calibrations
                         WHERE company_id = :companyId AND batch_id = :batchId AND revision = :revision
                         ORDER BY id
                        """)
                .param("companyId", companyId).param("batchId", batchId).param("revision", revision)
                .query().listOfRows();
    }

    public List<Map<String, Object>> findOfficialEvalRows(long companyId, long batchId) {
        return jdbc.sql("""
                        SELECT e.employee_no AS "employeeNo",
                               e.display_name AS "displayName",
                               e.job_level AS "jobLevel",
                               o.org_code AS "orgCode",
                               o.org_name AS "orgName",
                               p.position_code AS "positionCode",
                               p.position_name AS "positionName",
                               oe.performance_rating AS "performanceRating",
                               oe.potential_level AS "potentialLevel",
                               oe.successor_readiness AS "successorReadiness",
                               oe.period_label AS "periodLabel"
                          FROM talent_svc.talent_official_evaluations oe
                          JOIN talent_svc.talent_employees e ON e.id = oe.employee_id
                          LEFT JOIN talent_svc.talent_orgs o ON o.id = e.org_id
                          LEFT JOIN talent_svc.talent_positions p ON p.id = e.position_id
                         WHERE oe.company_id = :companyId AND oe.batch_id = :batchId
                         ORDER BY e.employee_no
                        """)
                .param("companyId", companyId).param("batchId", batchId).query().listOfRows();
    }

    private static BizException concurrentConflict() {
        return new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
    }

    public void ensureUpdated(int updatedRows) {
        if (updatedRows == 0) {
            throw concurrentConflict();
        }
    }
}
