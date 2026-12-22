package com.zhipinyuntu.hub.repository;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 中枢任务数据访问（hub_svc.hub_tasks；M1_CONTRACTS §7 / M2_CONTRACTS §2 / M4_CONTRACTS §3.3）。
 *
 * @author zhipinyuntu
 */
@Repository
public class HubTaskRepository {

    /** 任务类型：匹配评估。 */
    public static final String TASK_TYPE_MATCH_EVALUATE = "MATCH_EVALUATE";
    /** 任务类型：AI 面试出题（M2；zpy.interview.confirmed）。 */
    public static final String TASK_TYPE_INTERVIEW_QUESTIONS = "INTERVIEW_QUESTIONS";
    /** 任务类型：AI 面试评估（M2；zpy.interview.completed）。 */
    public static final String TASK_TYPE_INTERVIEW_EVALUATE = "INTERVIEW_EVALUATE";
    /** 任务类型：国金对练报告评估（TALENT_CONTRACTS §5；zpy.talent.coach.completed）。 */
    public static final String TASK_TYPE_TALENT_COACH_EVALUATE = "TALENT_COACH_EVALUATE";
    /** 任务类型：国金盘点洞察（TALENT_CONTRACTS §5；zpy.talent.insight.requested）。 */
    public static final String TASK_TYPE_TALENT_INVENTORY_INSIGHT = "TALENT_INVENTORY_INSIGHT";
    /** 任务类型：国金发展建议（TALENT_CONTRACTS §5；zpy.talent.devplan.requested）。 */
    public static final String TASK_TYPE_TALENT_DEV_PLAN = "TALENT_DEV_PLAN";

    private static final String COLUMNS =
            "id, task_type, biz_id, status, retry_count, error_msg, trace_id, output, created_at, updated_at";

    private static final RowMapper<HubTaskRow> ROW_MAPPER = (rs, rowNum) -> {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        OffsetDateTime updatedAt = rs.getObject("updated_at", OffsetDateTime.class);
        return new HubTaskRow(
                rs.getLong("id"),
                rs.getString("task_type"),
                rs.getString("biz_id"),
                rs.getString("status"),
                rs.getInt("retry_count"),
                rs.getString("error_msg"),
                rs.getString("trace_id"),
                rs.getString("output"),
                createdAt == null ? null : createdAt.toInstant(),
                updatedAt == null ? null : updatedAt.toInstant());
    };

    private final JdbcClient jdbcClient;

    public HubTaskRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 幂等插入任务：{@code INSERT ... ON CONFLICT (event_id) DO NOTHING}。
     *
     * @return 新插入的任务 id；{@code eventId} 已存在（重复消费）返回空
     */
    public Optional<Long> insertIfAbsent(String taskType, String bizId, String eventId,
                                         String inputJson, String traceId) {
        return jdbcClient.sql("""
                        INSERT INTO hub_svc.hub_tasks (task_type, biz_id, event_id, status, input, trace_id)
                        VALUES (:taskType, :bizId, :eventId, 'RUNNING', CAST(:input AS jsonb), :traceId)
                        ON CONFLICT (event_id) DO NOTHING
                        RETURNING id
                        """)
                .param("taskType", taskType)
                .param("bizId", bizId)
                .param("eventId", eventId)
                .param("input", inputJson, Types.VARCHAR)
                .param("traceId", traceId, Types.VARCHAR)
                .query(Long.class)
                .optional();
    }

    /**
     * 任务成功：status=DONE、output=结果 JSON。
     */
    public int markDone(long id, String outputJson) {
        return jdbcClient.sql("""
                        UPDATE hub_svc.hub_tasks
                        SET status = 'DONE', output = CAST(:output AS jsonb), error_msg = NULL, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("output", outputJson, Types.VARCHAR)
                .update();
    }

    /**
     * 任务终失败：status=FAILED、error_msg。
     */
    public int markFailed(long id, String errorMsg) {
        return jdbcClient.sql("""
                        UPDATE hub_svc.hub_tasks
                        SET status = 'FAILED', error_msg = :errorMsg, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("errorMsg", errorMsg, Types.VARCHAR)
                .update();
    }

    /**
     * 记录一次 AI 尝试失败（retry_count + 1）。
     */
    public int incrementRetry(long id) {
        return jdbcClient.sql("""
                        UPDATE hub_svc.hub_tasks
                        SET retry_count = retry_count + 1, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .update();
    }

    // ------------------------------------------------------------------
    // 管理端任务观测（HUB-05，M4_CONTRACTS §3.3）
    // ------------------------------------------------------------------

    /**
     * 管理端任务过滤总数：status / taskType 精确过滤（null 不过滤），
     * keywordPattern 非 null 时对 biz_id 做 ILIKE（模式已由 service 转义并包裹 {@code %...%}）。
     */
    public long countByFilter(String status, String taskType, String keywordPattern) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(
                "SELECT COUNT(*) FROM hub_svc.hub_tasks" + filterWhere(status, taskType, keywordPattern));
        spec = bindFilter(spec, status, taskType, keywordPattern);
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 管理端任务过滤分页查询（created_at DESC，同时间按 id DESC）。
     */
    public List<HubTaskRow> findByFilter(String status, String taskType, String keywordPattern,
                                         int limit, long offset) {
        JdbcClient.StatementSpec spec = jdbcClient.sql("SELECT " + COLUMNS + " FROM hub_svc.hub_tasks"
                        + filterWhere(status, taskType, keywordPattern)
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .param("limit", limit)
                .param("offset", offset);
        spec = bindFilter(spec, status, taskType, keywordPattern);
        List<HubTaskRow> rows = spec.query(ROW_MAPPER).list();
        return rows == null ? List.of() : rows;
    }

    private static String filterWhere(String status, String taskType, String keywordPattern) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (status != null) {
            where.append(" AND status = :status");
        }
        if (taskType != null) {
            where.append(" AND task_type = :taskType");
        }
        if (keywordPattern != null) {
            where.append(" AND biz_id ILIKE :keyword ESCAPE '\\'");
        }
        return where.toString();
    }

    private static JdbcClient.StatementSpec bindFilter(JdbcClient.StatementSpec spec, String status,
                                                       String taskType, String keywordPattern) {
        if (status != null) {
            spec = spec.param("status", status);
        }
        if (taskType != null) {
            spec = spec.param("taskType", taskType);
        }
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        return spec;
    }

    /**
     * 任务观测原始行（{@code output} 为 JSONB 文本，由 service 解析为 JSON 对象）。
     */
    public record HubTaskRow(
            long id,
            String taskType,
            String bizId,
            String status,
            int retryCount,
            String errorMsg,
            String traceId,
            String outputJson,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}
