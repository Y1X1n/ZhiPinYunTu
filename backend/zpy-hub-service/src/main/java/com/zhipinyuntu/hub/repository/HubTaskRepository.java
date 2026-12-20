package com.zhipinyuntu.hub.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.Optional;

/**
 * 中枢任务数据访问（hub_svc.hub_tasks；M1_CONTRACTS §7 / M2_CONTRACTS §2）。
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
}
