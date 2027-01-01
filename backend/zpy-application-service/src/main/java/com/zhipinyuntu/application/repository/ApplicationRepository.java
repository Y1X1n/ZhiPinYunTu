package com.zhipinyuntu.application.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.domain.Application;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 投递数据访问（PostgreSQL schema {@code application_svc}，表 {@code applications}）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL）；JSONB 字段（resume_snapshot / match_dimensions）
 * 通过 Jackson 与 {@link JsonNode} 互转。状态变更使用 {@code WHERE status = :expected} CAS 守卫。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class ApplicationRepository {

    private static final String COLUMNS =
            "id, job_id, company_id, seeker_user_id, resume_id, resume_snapshot, job_title, company_name, "
                    + "status, source, match_score, match_dimensions, match_reason, match_status, version, "
                    + "created_at, updated_at";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public ApplicationRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 插入投递（初始 SUBMITTED / PENDING / APPLY）；命中唯一约束（job_id+seeker_user_id 或 job_id+resume_id）
     * 时不插入并返回空（服务层映射 40001 重复投递）。
     *
     * @return 新投递 id；重复投递返回空
     */
    public Optional<Long> insert(long jobId, long companyId, long seekerUserId, String resumeId,
                                 String resumeSnapshotJson, String jobTitle, String companyName) {
        return jdbcClient.sql("""
                        INSERT INTO application_svc.applications
                            (job_id, company_id, seeker_user_id, resume_id, resume_snapshot, job_title, company_name,
                             status, source, match_status)
                        VALUES
                            (:jobId, :companyId, :seekerUserId, :resumeId, CAST(:resumeSnapshot AS jsonb),
                             :jobTitle, :companyName, 'SUBMITTED', 'APPLY', 'PENDING')
                        ON CONFLICT DO NOTHING
                        RETURNING id
                        """)
                .param("jobId", jobId)
                .param("companyId", companyId)
                .param("seekerUserId", seekerUserId)
                .param("resumeId", resumeId, Types.VARCHAR)
                .param("resumeSnapshot", resumeSnapshotJson, Types.VARCHAR)
                .param("jobTitle", jobTitle, Types.VARCHAR)
                .param("companyName", companyName, Types.VARCHAR)
                .query(Long.class)
                .optional();
    }

    public Optional<Application> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.applications WHERE id = :id")
                .param("id", id)
                .query(this::mapApplication)
                .optional();
    }

    /**
     * 加行锁读取（状态流转 / 匹配结果回写，防并发）。
     */
    public Optional<Application> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.applications WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapApplication)
                .optional();
    }

    public List<Application> findMine(long seekerUserId, int limit, long offset) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM application_svc.applications "
                        + "WHERE seeker_user_id = :seekerUserId "
                        + "ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .param("seekerUserId", seekerUserId)
                .param("limit", limit)
                .param("offset", offset)
                .query(this::mapApplication)
                .list();
    }

    public long countMine(long seekerUserId) {
        Long count = jdbcClient.sql("SELECT count(*) FROM application_svc.applications "
                        + "WHERE seeker_user_id = :seekerUserId")
                .param("seekerUserId", seekerUserId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /**
     * 本企业投递候选人列表：默认排序 {@code match_score DESC NULLS LAST, created_at DESC}。
     */
    public List<Application> findByCompany(long companyId, Long jobId, String status, int limit, long offset) {
        StringBuilder sql = new StringBuilder("SELECT ").append(COLUMNS)
                .append(" FROM application_svc.applications WHERE company_id = :companyId");
        if (jobId != null) {
            sql.append(" AND job_id = :jobId");
        }
        if (status != null) {
            sql.append(" AND status = :status");
        }
        sql.append(" ORDER BY match_score DESC NULLS LAST, created_at DESC, id DESC LIMIT :limit OFFSET :offset");
        StatementSpec spec = jdbcClient.sql(sql.toString())
                .param("companyId", companyId)
                .param("limit", limit)
                .param("offset", offset);
        if (jobId != null) {
            spec = spec.param("jobId", jobId);
        }
        if (status != null) {
            spec = spec.param("status", status);
        }
        return spec.query(this::mapApplication).list();
    }

    public long countByCompany(long companyId, Long jobId, String status) {
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM application_svc.applications "
                + "WHERE company_id = :companyId");
        if (jobId != null) {
            sql.append(" AND job_id = :jobId");
        }
        if (status != null) {
            sql.append(" AND status = :status");
        }
        StatementSpec spec = jdbcClient.sql(sql.toString()).param("companyId", companyId);
        if (jobId != null) {
            spec = spec.param("jobId", jobId);
        }
        if (status != null) {
            spec = spec.param("status", status);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 写入匹配成功结果（score / dimensions / reason，match_status=DONE）；不改变 status（状态推进由
     * {@link #advanceToReview} 以 CAS 完成）。
     */
    public int updateMatchDone(long id, int score, String dimensionsJson, String reason) {
        return jdbcClient.sql("""
                        UPDATE application_svc.applications
                        SET match_score = :score,
                            match_dimensions = CAST(:dimensions AS jsonb),
                            match_reason = :reason,
                            match_status = 'DONE',
                            updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("score", score)
                .param("dimensions", dimensionsJson, Types.VARCHAR)
                .param("reason", reason, Types.VARCHAR)
                .update();
    }

    /**
     * 写入匹配失败状态（match_status=FAILED）；不改变 status。
     */
    public int updateMatchFailed(long id) {
        // 迟到的 FAILED 回调不得覆盖已 DONE 的匹配结果（Hub 成功回写响应丢失时会误判失败并补发 FAILED）
        return jdbcClient.sql("UPDATE application_svc.applications "
                        + "SET match_status = 'FAILED', updated_at = now() "
                        + "WHERE id = :id AND (match_status IS NULL OR match_status <> 'DONE')")
                .param("id", id)
                .update();
    }

    /**
     * 匹配评估开始：SUBMITTED → MATCHING、match_status=RUNNING（CAS：仅当 status = expectedStatus）。
     */
    public int updateMatchRunning(long id, String expectedStatus) {
        return jdbcClient.sql("""
                        UPDATE application_svc.applications
                        SET status = 'MATCHING', match_status = 'RUNNING', version = version + 1, updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("expectedStatus", expectedStatus)
                .update();
    }

    /**
     * 匹配结果回写推进：→ TO_REVIEW（CAS：仅当 status = expectedStatus ∈ {SUBMITTED, MATCHING}）。
     */
    public int advanceToReview(long id, String expectedStatus) {
        return jdbcClient.sql("""
                        UPDATE application_svc.applications
                        SET status = 'TO_REVIEW', version = version + 1, updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("expectedStatus", expectedStatus)
                .update();
    }

    /**
     * 通用状态流转（CAS：仅当 status = expectedStatus）。
     */
    public int updateStatus(long id, String expectedStatus, String newStatus) {
        return jdbcClient.sql("""
                        UPDATE application_svc.applications
                        SET status = :newStatus, version = version + 1, updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("expectedStatus", expectedStatus)
                .param("newStatus", newStatus)
                .update();
    }

    private Application mapApplication(ResultSet rs, int rowNum) throws SQLException {
        return new Application(
                rs.getLong("id"),
                rs.getLong("job_id"),
                rs.getLong("company_id"),
                rs.getLong("seeker_user_id"),
                rs.getString("resume_id"),
                readJson(rs.getString("resume_snapshot")),
                rs.getString("job_title"),
                rs.getString("company_name"),
                rs.getString("status"),
                rs.getString("source"),
                rs.getObject("match_score", Integer.class),
                readJson(rs.getString("match_dimensions")),
                rs.getString("match_reason"),
                rs.getString("match_status"),
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }
}
