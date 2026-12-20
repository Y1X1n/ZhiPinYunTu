package com.zhipinyuntu.application.repository;

import com.zhipinyuntu.application.dto.ApplicationTimelineItem;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 投递状态时间线数据访问（application_svc.application_timeline，只追加）。
 *
 * @author zhipinyuntu
 */
@Repository
public class TimelineRepository {

    private final JdbcClient jdbcClient;

    public TimelineRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 追加一条状态流转记录。
     *
     * @param applicationId 投递 id
     * @param fromStatus    原状态（首次投递为 null）
     * @param toStatus      目标状态
     * @param operatorType  USER / HR / ADMIN / SYSTEM
     * @param operatorId    操作者 uid（SYSTEM 为 null）
     * @param remark        备注（可空）
     */
    public void insert(long applicationId, String fromStatus, String toStatus,
                       String operatorType, Long operatorId, String remark) {
        jdbcClient.sql("""
                        INSERT INTO application_svc.application_timeline
                            (application_id, from_status, to_status, operator_type, operator_id, remark)
                        VALUES
                            (:applicationId, :fromStatus, :toStatus, :operatorType, :operatorId, :remark)
                        """)
                .param("applicationId", applicationId)
                .param("fromStatus", fromStatus, Types.VARCHAR)
                .param("toStatus", toStatus)
                .param("operatorType", operatorType, Types.VARCHAR)
                .param("operatorId", operatorId, Types.BIGINT)
                .param("remark", remark, Types.VARCHAR)
                .update();
    }

    /**
     * 按时间升序查询投递的时间线（{@code fromStatus, toStatus, operatorType, remark, createdAt}）。
     */
    public List<ApplicationTimelineItem> findByApplicationId(long applicationId) {
        return jdbcClient.sql("""
                        SELECT from_status, to_status, operator_type, remark, created_at
                        FROM application_svc.application_timeline
                        WHERE application_id = :applicationId
                        ORDER BY created_at ASC, id ASC
                        """)
                .param("applicationId", applicationId)
                .query((rs, rowNum) -> new ApplicationTimelineItem(
                        rs.getString("from_status"),
                        rs.getString("to_status"),
                        rs.getString("operator_type"),
                        rs.getString("remark"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }
}
