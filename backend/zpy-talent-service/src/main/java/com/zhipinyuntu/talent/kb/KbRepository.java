package com.zhipinyuntu.talent.kb;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 知识包、知识条目与规则配置数据访问。全部 SQL 显式带 talent_svc 前缀并参数化。
 * 注意 V1 的 kb_items 无 version 列，条目行版本令牌使用 PG 行 xmin 事务号（每次 UPDATE 自动变化）。
 */
@Repository
public class KbRepository {

    public record PackageRow(long id, long companyId, int versionNo, String name, String status,
                             Long baseVersionId, boolean isDefault, String remark, long version,
                             long createdBy, Long publishedBy, String publishedAt, long itemCount) {
    }

    public record ItemRow(long id, long packageId, long companyId, String itemCode, String kbType,
                          String title, String jobFamily, String jobLevel, Long positionId,
                          String dimensionCode, String content, String structuredJson, BigDecimal weight,
                          boolean enabled, String vectorStatus, long version) {
    }

    public record ItemFields(String itemCode, String kbType, String title, String jobFamily, String jobLevel,
                             Long positionId, String dimensionCode, String content, String structuredJson,
                             BigDecimal weight, boolean enabled) {
    }

    public record RuleRow(long id, long companyId, String ruleSet, int versionNo, String configJson,
                          String status, boolean isActive, long createdBy, Long publishedBy,
                          String publishedAt, long version) {
    }

    public record BatchScopeRow(long id, Long scopeOrgId, Long createdBy) {
    }

    private static final String PACKAGE_COLUMNS = """
            p.id, p.company_id, p.version_no, p.name, p.status, p.base_version_id, p.is_default,
            p.remark, p.version, p.created_by, p.published_by, p.published_at,
            (SELECT COUNT(*) FROM talent_svc.talent_kb_items ic WHERE ic.package_id = p.id) AS item_count
            """;

    private static final String ITEM_COLUMNS = """
            i.id, i.package_id, i.company_id, i.item_code, i.kb_type, i.title, i.job_family, i.job_level,
            i.position_id, i.dimension_code, i.content, i.structured::text AS structured_json, i.weight,
            i.enabled, i.vector_status, (i.xmin::text::bigint) AS row_version
            """;

    private static final String RULE_COLUMNS = """
            r.id, r.company_id, r.rule_set, r.version_no, r.config_json::text AS config_json, r.status,
            r.is_active, r.created_by, r.published_by, r.published_at, r.version
            """;

    private final JdbcClient jdbcClient;

    public KbRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public void lockAdvisory(String lockKey) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(hashtext(:lockKey))")
                .param("lockKey", lockKey)
                .query((rs, rowNum) -> 0)
                .single();
    }

    public List<PackageRow> findPackages(long companyId, String status, int offset, int limit) {
        StringBuilder where = new StringBuilder(" WHERE p.company_id = :companyId ");
        Map<String, Object> params = new HashMap<>();
        params.put("companyId", companyId);
        if (status != null && !status.isBlank()) {
            where.append(" AND p.status = :status ");
            params.put("status", status);
        }
        String sql = "SELECT " + PACKAGE_COLUMNS + " FROM talent_svc.talent_kb_packages p " + where
                + " ORDER BY p.version_no DESC, p.id DESC LIMIT :limit OFFSET :offset";
        params.put("limit", limit);
        params.put("offset", offset);
        return bind(sql, params).query(this::mapPackage).list();
    }

    public long countPackages(long companyId, String status) {
        StringBuilder where = new StringBuilder(" WHERE company_id = :companyId ");
        Map<String, Object> params = new HashMap<>();
        params.put("companyId", companyId);
        if (status != null && !status.isBlank()) {
            where.append(" AND status = :status ");
            params.put("status", status);
        }
        return bind("SELECT COUNT(*) FROM talent_svc.talent_kb_packages " + where, params)
                .query(Long.class).single();
    }

    public Optional<PackageRow> findPackage(long companyId, long packageId, boolean forUpdate) {
        String sql = "SELECT " + PACKAGE_COLUMNS + " FROM talent_svc.talent_kb_packages p "
                + "WHERE p.company_id = :companyId AND p.id = :id" + (forUpdate ? " FOR UPDATE OF p" : "");
        Map<String, Object> params = new HashMap<>();
        params.put("companyId", companyId);
        params.put("id", packageId);
        return bind(sql, params).query(this::mapPackage).optional();
    }

    public int nextPackageVersion(long companyId) {
        return jdbcClient.sql("SELECT COALESCE(MAX(version_no), 0) + 1 FROM talent_svc.talent_kb_packages WHERE company_id = :companyId")
                .param("companyId", companyId)
                .query(Integer.class).single();
    }

    public long insertPackage(long companyId, int versionNo, String name, String remark, Long baseVersionId, long createdBy) {
        String sql = """
                INSERT INTO talent_svc.talent_kb_packages
                  (company_id, version_no, name, status, base_version_id, is_default, remark, created_by)
                VALUES (:companyId, :versionNo, :name, 'DRAFT', :baseVersionId, FALSE, CAST(:remark AS TEXT), :createdBy)
                RETURNING id
                """;
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("versionNo", versionNo)
                .param("name", name)
                .param("baseVersionId", baseVersionId, Types.BIGINT)
                .param("createdBy", createdBy);
        spec = spec.param("remark", remark, Types.VARCHAR);
        return spec.query(Long.class).single();
    }

    public int copyItems(long companyId, long sourcePackageId, long targetPackageId) {
        String sql = """
                INSERT INTO talent_svc.talent_kb_items
                  (package_id, company_id, item_code, kb_type, title, job_family, job_level, position_id,
                   dimension_code, content, structured, weight, enabled, vector_status)
                SELECT :targetPackageId, company_id, item_code, kb_type, title, job_family, job_level, position_id,
                       dimension_code, content, structured, weight, enabled, 'PENDING'
                FROM talent_svc.talent_kb_items
                WHERE package_id = :sourcePackageId AND company_id = :companyId
                ON CONFLICT (package_id, item_code) DO NOTHING
                """;
        return jdbcClient.sql(sql)
                .param("targetPackageId", targetPackageId)
                .param("sourcePackageId", sourcePackageId)
                .param("companyId", companyId)
                .update();
    }

    public int updatePackageDraft(long companyId, long packageId, String name, String remark,
                                  boolean isDefault, long expectedVersion) {
        String sql = """
                UPDATE talent_svc.talent_kb_packages
                SET name = :name, remark = CAST(:remark AS VARCHAR), is_default = :isDefault,
                    version = version + 1, updated_at = now()
                WHERE company_id = :companyId AND id = :id AND status = 'DRAFT' AND version = :expectedVersion
                """;
        return jdbcClient.sql(sql)
                .param("name", name)
                .param("remark", remark, Types.VARCHAR)
                .param("isDefault", isDefault)
                .param("companyId", companyId)
                .param("id", packageId)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public List<ItemRow> findItems(long companyId, long packageId, boolean enabledOnly) {
        String sql = "SELECT " + ITEM_COLUMNS + " FROM talent_svc.talent_kb_items i "
                + "WHERE i.company_id = :companyId AND i.package_id = :packageId"
                + (enabledOnly ? " AND i.enabled = TRUE" : "")
                + " ORDER BY i.kb_type, i.item_code, i.id";
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("packageId", packageId)
                .query(this::mapItem).list();
    }

    public List<ItemRow> findAllItemsByPackageIds(Collection<Long> packageIds) {
        if (packageIds == null || packageIds.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT " + ITEM_COLUMNS + " FROM talent_svc.talent_kb_items i "
                + "WHERE i.package_id IN (:packageIds) ORDER BY i.item_code, i.id";
        return jdbcClient.sql(sql).param("packageIds", packageIds).query(this::mapItem).list();
    }

    public Optional<ItemRow> findItem(long companyId, long itemId, boolean forUpdate) {
        String sql = "SELECT " + ITEM_COLUMNS + " FROM talent_svc.talent_kb_items i "
                + "WHERE i.company_id = :companyId AND i.id = :id" + (forUpdate ? " FOR UPDATE OF i" : "");
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("id", itemId)
                .query(this::mapItem).optional();
    }

    public boolean existsItemCode(long packageId, String itemCode, Long excludeItemId) {
        String sql = "SELECT EXISTS (SELECT 1 FROM talent_svc.talent_kb_items WHERE package_id = :packageId "
                + "AND item_code = :itemCode AND (CAST(:excludeId AS BIGINT) IS NULL OR id <> :excludeId))";
        Boolean exists = jdbcClient.sql(sql)
                .param("packageId", packageId)
                .param("itemCode", itemCode)
                .param("excludeId", excludeItemId, Types.BIGINT)
                .query(Boolean.class).single();
        return Boolean.TRUE.equals(exists);
    }

    public boolean positionBelongsToCompany(long companyId, long positionId) {
        Boolean exists = jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM talent_svc.talent_positions WHERE company_id = :companyId AND id = :id)")
                .param("companyId", companyId).param("id", positionId).query(Boolean.class).single();
        return Boolean.TRUE.equals(exists);
    }

    public long insertItem(long companyId, long packageId, ItemFields f) {
        String sql = """
                INSERT INTO talent_svc.talent_kb_items
                  (package_id, company_id, item_code, kb_type, title, job_family, job_level, position_id,
                   dimension_code, content, structured, weight, enabled, vector_status)
                VALUES (:packageId, :companyId, :itemCode, :kbType, :title,
                        CAST(:jobFamily AS VARCHAR), CAST(:jobLevel AS VARCHAR), :positionId,
                        CAST(:dimensionCode AS VARCHAR), :content, CAST(:structuredJson AS jsonb),
                        :weight, :enabled, 'PENDING')
                RETURNING id
                """;
        return jdbcClient.sql(sql)
                .param("packageId", packageId)
                .param("companyId", companyId)
                .param("itemCode", f.itemCode())
                .param("kbType", f.kbType())
                .param("title", f.title())
                .param("jobFamily", f.jobFamily(), Types.VARCHAR)
                .param("jobLevel", f.jobLevel(), Types.VARCHAR)
                .param("positionId", f.positionId(), Types.BIGINT)
                .param("dimensionCode", f.dimensionCode(), Types.VARCHAR)
                .param("content", f.content())
                .param("structuredJson", f.structuredJson())
                .param("weight", f.weight(), Types.NUMERIC)
                .param("enabled", f.enabled())
                .query(Long.class).single();
    }

    public int updateItem(long itemId, ItemFields f) {
        String sql = """
                UPDATE talent_svc.talent_kb_items
                SET item_code = :itemCode, kb_type = :kbType, title = :title,
                    job_family = :jobFamily, job_level = :jobLevel, position_id = :positionId,
                    dimension_code = :dimensionCode, content = :content,
                    structured = CAST(:structuredJson AS jsonb), weight = :weight, enabled = :enabled,
                    vector_status = 'PENDING', updated_at = now()
                WHERE id = :itemId
                """;
        return jdbcClient.sql(sql)
                .param("itemCode", f.itemCode())
                .param("kbType", f.kbType())
                .param("title", f.title())
                .param("jobFamily", f.jobFamily(), Types.VARCHAR)
                .param("jobLevel", f.jobLevel(), Types.VARCHAR)
                .param("positionId", f.positionId(), Types.BIGINT)
                .param("dimensionCode", f.dimensionCode(), Types.VARCHAR)
                .param("content", f.content())
                .param("structuredJson", f.structuredJson())
                .param("weight", f.weight(), Types.NUMERIC)
                .param("enabled", f.enabled())
                .param("itemId", itemId)
                .update();
    }

    public int deleteItem(long itemId) {
        return jdbcClient.sql("DELETE FROM talent_svc.talent_kb_items WHERE id = :itemId")
                .param("itemId", itemId).update();
    }

    public void clearOtherDefaults(long companyId, long excludePackageId) {
        jdbcClient.sql("""
                        UPDATE talent_svc.talent_kb_packages
                        SET is_default = FALSE, version = version + 1, updated_at = now()
                        WHERE company_id = :companyId AND id <> :excludeId AND is_default = TRUE
                        """)
                .param("companyId", companyId)
                .param("excludeId", excludePackageId)
                .update();
    }

    public int publishPackage(long companyId, long packageId, boolean isDefault, long publishedBy) {
        String sql = """
                UPDATE talent_svc.talent_kb_packages
                SET status = 'PUBLISHED', is_default = :isDefault, published_by = :publishedBy,
                    published_at = now(), version = version + 1, updated_at = now()
                WHERE company_id = :companyId AND id = :id AND status = 'DRAFT'
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("id", packageId)
                .param("isDefault", isDefault)
                .param("publishedBy", publishedBy)
                .update();
    }

    public int archivePackage(long companyId, long packageId, long expectedVersion) {
        String sql = """
                UPDATE talent_svc.talent_kb_packages
                SET status = 'ARCHIVED', is_default = FALSE, version = version + 1, updated_at = now()
                WHERE company_id = :companyId AND id = :id AND status = 'PUBLISHED' AND version = :expectedVersion
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("id", packageId)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public void updateItemVectorStatus(long companyId, long packageId, Collection<Long> itemIds, String status) {
        if (itemIds == null || itemIds.isEmpty()) {
            return;
        }
        jdbcClient.sql("""
                        UPDATE talent_svc.talent_kb_items
                        SET vector_status = :status, updated_at = now()
                        WHERE company_id = :companyId AND package_id = :packageId AND id IN (:itemIds)
                        """)
                .param("status", status)
                .param("companyId", companyId)
                .param("packageId", packageId)
                .param("itemIds", itemIds)
                .update();
    }

    public void markDisabledVectorSkipped(long companyId, long packageId) {
        jdbcClient.sql("""
                        UPDATE talent_svc.talent_kb_items
                        SET vector_status = 'SKIPPED', updated_at = now()
                        WHERE company_id = :companyId AND package_id = :packageId AND enabled = FALSE
                        """)
                .param("companyId", companyId)
                .param("packageId", packageId)
                .update();
    }

    public List<RuleRow> findRules(long companyId, String ruleSet, boolean publishedOnly, boolean activeOnly) {
        StringBuilder where = new StringBuilder(" WHERE r.company_id = :companyId ");
        Map<String, Object> params = new HashMap<>();
        params.put("companyId", companyId);
        if (ruleSet != null && !ruleSet.isBlank()) {
            where.append(" AND r.rule_set = :ruleSet ");
            params.put("ruleSet", ruleSet);
        }
        if (publishedOnly) {
            where.append(" AND r.status = 'PUBLISHED' ");
        }
        if (activeOnly) {
            where.append(" AND r.is_active = TRUE ");
        }
        return bind("SELECT " + RULE_COLUMNS + " FROM talent_svc.talent_rule_configs r " + where
                + " ORDER BY r.rule_set, r.version_no DESC, r.id DESC", params).query(this::mapRule).list();
    }

    public Optional<RuleRow> findRule(long companyId, long ruleId, boolean forUpdate) {
        String sql = "SELECT " + RULE_COLUMNS + " FROM talent_svc.talent_rule_configs r "
                + "WHERE r.company_id = :companyId AND r.id = :id" + (forUpdate ? " FOR UPDATE OF r" : "");
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("id", ruleId)
                .query(this::mapRule).optional();
    }

    public Optional<RuleRow> findActiveRule(long companyId, String ruleSet) {
        String sql = "SELECT " + RULE_COLUMNS + " FROM talent_svc.talent_rule_configs r "
                + "WHERE r.company_id = :companyId AND r.rule_set = :ruleSet AND r.status = 'PUBLISHED' AND r.is_active = TRUE "
                + "ORDER BY r.version_no DESC LIMIT 1";
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("ruleSet", ruleSet)
                .query(this::mapRule).optional();
    }

    public int nextRuleVersion(long companyId, String ruleSet) {
        return jdbcClient.sql("""
                        SELECT COALESCE(MAX(version_no), 0) + 1 FROM talent_svc.talent_rule_configs
                        WHERE company_id = :companyId AND rule_set = :ruleSet
                        """)
                .param("companyId", companyId)
                .param("ruleSet", ruleSet)
                .query(Integer.class).single();
    }

    public long insertRule(long companyId, String ruleSet, int versionNo, String configJson, long createdBy) {
        String sql = """
                INSERT INTO talent_svc.talent_rule_configs
                  (company_id, rule_set, version_no, config_json, status, is_active, created_by)
                VALUES (:companyId, :ruleSet, :versionNo, CAST(:configJson AS jsonb), 'DRAFT', FALSE, :createdBy)
                RETURNING id
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("ruleSet", ruleSet)
                .param("versionNo", versionNo)
                .param("configJson", configJson)
                .param("createdBy", createdBy)
                .query(Long.class).single();
    }

    public int updateRuleDraft(long companyId, long ruleId, String configJson, long expectedVersion) {
        String sql = """
                UPDATE talent_svc.talent_rule_configs
                SET config_json = CAST(:configJson AS jsonb), version = version + 1, updated_at = now()
                WHERE company_id = :companyId AND id = :id AND status = 'DRAFT' AND version = :expectedVersion
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("id", ruleId)
                .param("configJson", configJson)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public void deactivateOtherRules(long companyId, String ruleSet, long excludeRuleId) {
        jdbcClient.sql("""
                        UPDATE talent_svc.talent_rule_configs
                        SET is_active = FALSE, version = version + 1, updated_at = now()
                        WHERE company_id = :companyId AND rule_set = :ruleSet AND is_active = TRUE AND id <> :excludeId
                        """)
                .param("companyId", companyId)
                .param("ruleSet", ruleSet)
                .param("excludeId", excludeRuleId)
                .update();
    }

    public int publishRule(long companyId, long ruleId, boolean isActive, long publishedBy) {
        String sql = """
                UPDATE talent_svc.talent_rule_configs
                SET status = 'PUBLISHED', is_active = :isActive, published_by = :publishedBy,
                    published_at = now(), version = version + 1, updated_at = now()
                WHERE company_id = :companyId AND id = :id AND status = 'DRAFT'
                """;
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("id", ruleId)
                .param("isActive", isActive)
                .param("publishedBy", publishedBy)
                .update();
    }

    public Optional<BatchScopeRow> findInventoryBatchScope(long companyId, long batchId) {
        String sql = "SELECT id, scope_org_id, created_by FROM talent_svc.talent_inventory_batches "
                + "WHERE company_id = :companyId AND id = :batchId";
        return jdbcClient.sql(sql)
                .param("companyId", companyId)
                .param("batchId", batchId)
                .query((rs, rowNum) -> new BatchScopeRow(rs.getLong("id"),
                        (Long) rs.getObject("scope_org_id"), (Long) rs.getObject("created_by")))
                .optional();
    }

    private JdbcClient.StatementSpec bind(String sql, Map<String, Object> params) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec;
    }

    private PackageRow mapPackage(ResultSet rs, int rowNum) throws SQLException {
        return new PackageRow(rs.getLong("id"), rs.getLong("company_id"), rs.getInt("version_no"),
                rs.getString("name"), rs.getString("status"), (Long) rs.getObject("base_version_id"),
                rs.getBoolean("is_default"), rs.getString("remark"), rs.getLong("version"),
                rs.getLong("created_by"), (Long) rs.getObject("published_by"),
                timeText(rs, "published_at"), rs.getLong("item_count"));
    }

    private ItemRow mapItem(ResultSet rs, int rowNum) throws SQLException {
        return new ItemRow(rs.getLong("id"), rs.getLong("package_id"), rs.getLong("company_id"),
                rs.getString("item_code"), rs.getString("kb_type"), rs.getString("title"),
                rs.getString("job_family"), rs.getString("job_level"), (Long) rs.getObject("position_id"),
                rs.getString("dimension_code"), rs.getString("content"), rs.getString("structured_json"),
                rs.getBigDecimal("weight"), rs.getBoolean("enabled"), rs.getString("vector_status"),
                rs.getLong("row_version"));
    }

    private RuleRow mapRule(ResultSet rs, int rowNum) throws SQLException {
        return new RuleRow(rs.getLong("id"), rs.getLong("company_id"), rs.getString("rule_set"),
                rs.getInt("version_no"), rs.getString("config_json"), rs.getString("status"),
                rs.getBoolean("is_active"), rs.getLong("created_by"), (Long) rs.getObject("published_by"),
                timeText(rs, "published_at"), rs.getLong("version"));
    }

    private static String timeText(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toString();
    }
}
