package com.zhipinyuntu.job.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.job.domain.JobReview;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;

/**
 * 职位内容风控审核记录数据访问（PostgreSQL，schema {@code job_svc}，表 {@code job_reviews}；只追加 + 回填结论）。
 *
 * @author zhipinyuntu
 */
@Repository
public class JobReviewRepository {

    private static final String COLUMNS =
            "id, job_id, risk_level, hit_items, summary, decision, reason, reviewer_id, created_at";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public JobReviewRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 提交发布时写入审核记录（decision / reason / reviewer_id 为空，等待人工审核）。
     *
     * @return 审核记录 id
     */
    public long insert(long jobId, String riskLevel, JsonNode hitItems, String summary) {
        Long id = jdbcClient.sql("""
                        INSERT INTO job_svc.job_reviews (job_id, risk_level, hit_items, summary)
                        VALUES (:jobId, :riskLevel, CAST(:hitItems AS jsonb), :summary)
                        RETURNING id
                        """)
                .param("jobId", jobId)
                .param("riskLevel", riskLevel, Types.VARCHAR)
                .param("hitItems", toJson(hitItems), Types.VARCHAR)
                .param("summary", summary, Types.VARCHAR)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入审核记录未返回 id");
        }
        return id;
    }

    /**
     * 最新一条审核记录（按 id 倒序）。
     */
    public Optional<JobReview> findLatestByJobId(long jobId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM job_svc.job_reviews "
                        + "WHERE job_id = :jobId ORDER BY id DESC LIMIT 1")
                .param("jobId", jobId)
                .query(this::mapReview)
                .optional();
    }

    /**
     * 回填审核结论（APPROVE / REJECT + 原因 + 审核人）。
     */
    public int updateDecision(long reviewId, String decision, String reason, long reviewerId) {
        return jdbcClient.sql("""
                        UPDATE job_svc.job_reviews
                        SET decision = :decision, reason = :reason, reviewer_id = :reviewerId
                        WHERE id = :reviewId
                        """)
                .param("reviewId", reviewId)
                .param("decision", decision)
                .param("reason", reason, Types.VARCHAR)
                .param("reviewerId", reviewerId)
                .update();
    }

    private JobReview mapReview(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new JobReview(
                rs.getLong("id"),
                rs.getLong("job_id"),
                rs.getString("risk_level"),
                parseJson(rs.getString("hit_items")),
                rs.getString("summary"),
                rs.getString("decision"),
                rs.getString("reason"),
                rs.getObject("reviewer_id", Long.class),
                createdAt == null ? null
                        : createdAt.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime());
    }

    private JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析 hit_items JSONB 失败", ex);
        }
    }

    private String toJson(JsonNode json) {
        if (json == null || json.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化 hit_items 失败", ex);
        }
    }
}
