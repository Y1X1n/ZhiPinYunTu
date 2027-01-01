package com.zhipinyuntu.talent.inventory.approval;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 盘点 AI 洞察专用仓储（仅读批次统计/规则异常并写批次洞察字段，完全隔离正式评价与校准草稿写依赖）。
 */
@Repository
public class InventoryInsightRepository {

    public record InsightBatch(
            long id,
            long companyId,
            int currentRevision,
            Long activeRuleConfigId,
            Long scopeOrgId,
            String dataHash,
            String statsSnapshotJson,
            String ruleSummaryJson,
            String insightStatus,
            String activeInsightToken,
            String aiInsightJson,
            String aiGuardReportJson,
            Object updatedAt) {
    }

    public record IssueBrief(
            long id,
            String ruleCode,
            String severity,
            String status,
            String bizKey,
            String detail,
            Double metricValue,
            Integer rowIndex) {
    }

    private static final String BATCH_SELECT = """
            SELECT id, company_id, current_revision, active_rule_config_id, scope_org_id, data_hash,
                   stats_snapshot::text AS stats_text, rule_summary_json::text AS summary_text,
                   insight_status, active_insight_token,
                   ai_insight_json::text AS ai_insight_text, ai_guard_report::text AS ai_guard_text,
                   updated_at
            FROM talent_svc.talent_inventory_batches
            """;

    private final JdbcClient jdbcClient;

    public InventoryInsightRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<InsightBatch> findBatch(long batchId) {
        return jdbcClient.sql(BATCH_SELECT + " WHERE id = :id")
                .param("id", batchId)
                .query((rs, rn) -> mapBatch(rs))
                .optional();
    }

    /** 用户态查询：强制按租户过滤，防跨企业按 id 枚举读写他人批次洞察。 */
    public Optional<InsightBatch> findBatch(long companyId, long batchId) {
        return jdbcClient.sql(BATCH_SELECT + " WHERE id = :id AND company_id = :companyId")
                .param("id", batchId)
                .param("companyId", companyId)
                .query((rs, rn) -> mapBatch(rs))
                .optional();
    }

    public Optional<InsightBatch> findBatchForUpdate(long batchId) {
        return jdbcClient.sql(BATCH_SELECT + " WHERE id = :id FOR UPDATE")
                .param("id", batchId)
                .query((rs, rn) -> mapBatch(rs))
                .optional();
    }

    private InsightBatch mapBatch(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new InsightBatch(
                rs.getLong("id"),
                rs.getLong("company_id"),
                rs.getInt("current_revision"),
                (Long) rs.getObject("active_rule_config_id"),
                (Long) rs.getObject("scope_org_id"),
                rs.getString("data_hash"),
                rs.getString("stats_text"),
                rs.getString("summary_text"),
                rs.getString("insight_status"),
                rs.getString("active_insight_token"),
                rs.getString("ai_insight_text"),
                rs.getString("ai_guard_text"),
                rs.getObject("updated_at"));
    }

    public int saveOfflineInsight(long batchId, String aiInsightJson, String guardReportJson) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET ai_insight_json = :aiInsight::jsonb,
                            ai_guard_report = :guardReport::jsonb,
                            insight_status = 'DONE',
                            active_insight_token = NULL,
                            updated_at = now()
                        WHERE id = :batchId
                        """)
                .param("aiInsight", aiInsightJson)
                .param("guardReport", guardReportJson)
                .param("batchId", batchId)
                .update();
    }

    public int markInsightPending(long batchId, String taskToken) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET active_insight_token = :taskToken, insight_status = 'PENDING', updated_at = now()
                        WHERE id = :batchId
                        """)
                .param("taskToken", taskToken)
                .param("batchId", batchId)
                .update();
    }

    public int applyInsightDone(long batchId, String aiInsightJson, String guardReportJson) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET ai_insight_json = :aiInsight::jsonb,
                            ai_guard_report = :guardReport::jsonb,
                            insight_status = 'DONE',
                            version = version + 1,
                            updated_at = now()
                        WHERE id = :batchId
                        """)
                .param("aiInsight", aiInsightJson)
                .param("guardReport", guardReportJson)
                .param("batchId", batchId)
                .update();
    }

    public int applyInsightFailed(long batchId) {
        return jdbcClient.sql("""
                        UPDATE talent_svc.talent_inventory_batches
                        SET insight_status = 'FAILED', updated_at = now()
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
    }

    public List<IssueBrief> findInsightIssues(long batchId, int revision) {
        return jdbcClient.sql("""
                        SELECT id, rule_code, severity, status, biz_key, detail, metric_value, row_index
                        FROM talent_svc.talent_inventory_issues
                        WHERE batch_id = :batchId AND revision = :revision
                        ORDER BY CASE
                            WHEN status = 'OPEN' AND severity = 'BLOCKER' THEN 0
                            WHEN status = 'OPEN' AND severity = 'WARNING' THEN 1
                            WHEN status = 'OPEN' THEN 2
                            ELSE 3 END ASC, id ASC
                        """)
                .param("batchId", batchId)
                .param("revision", revision)
                .query((rs, rn) -> new IssueBrief(
                        rs.getLong("id"),
                        rs.getString("rule_code"),
                        rs.getString("severity"),
                        rs.getString("status"),
                        rs.getString("biz_key"),
                        rs.getString("detail"),
                        rs.getBigDecimal("metric_value") == null ? null : rs.getBigDecimal("metric_value").doubleValue(),
                        (Integer) rs.getObject("row_index")))
                .list();
    }

    public long countEmployeeRows(long batchId, int revision) {
        return jdbcClient.sql("""
                        SELECT count(*) FROM talent_svc.talent_inventory_staging_rows
                        WHERE batch_id = :batchId AND revision = :revision AND entity_type = 'EMPLOYEE'
                        """)
                .param("batchId", batchId)
                .param("revision", revision)
                .query(Long.class)
                .single();
    }

    public Optional<Integer> findRuleConfigVersion(Long ruleConfigId) {
        if (ruleConfigId == null) {
            return Optional.empty();
        }
        return jdbcClient.sql("SELECT version_no FROM talent_svc.talent_rule_configs WHERE id = :id")
                .param("id", ruleConfigId)
                .query(Integer.class)
                .optional();
    }
}
