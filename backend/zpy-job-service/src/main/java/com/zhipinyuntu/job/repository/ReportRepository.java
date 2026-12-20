package com.zhipinyuntu.job.repository;

import com.zhipinyuntu.job.domain.Report;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * 职位举报记录数据访问（PostgreSQL，schema {@code job_svc}，表 {@code reports}；M3_CONTRACTS §3）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL）；时间字段统一转换为服务器时区偏移时间（如 +08:00）输出。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class ReportRepository {

    private static final String COLUMNS =
            "id, job_id, job_title, reporter_user_id, reason, detail, status, "
                    + "handled_by, handle_note, handled_at, created_at, updated_at";

    private final JdbcClient jdbcClient;

    public ReportRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    // ------------------------------------------------------------------ 写入

    /**
     * 新建待处理举报（status=PENDING），返回自增 id。
     */
    public long insert(long jobId, String jobTitle, long reporterUserId, String reason, String detail) {
        Long id = jdbcClient.sql("""
                        INSERT INTO job_svc.reports (job_id, job_title, reporter_user_id, reason, detail, status)
                        VALUES (:jobId, :jobTitle, :reporterUserId, :reason, :detail, 'PENDING')
                        RETURNING id
                        """)
                .param("jobId", jobId)
                .param("jobTitle", jobTitle, Types.VARCHAR)
                .param("reporterUserId", reporterUserId)
                .param("reason", reason)
                .param("detail", detail, Types.VARCHAR)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入举报记录未返回 id");
        }
        return id;
    }

    /**
     * 回填举报处置结果（RESOLVED / DISMISSED + 处理人 + 备注 + 处理时间）。
     */
    public int updateHandled(long id, String status, long handledBy, String handleNote) {
        return jdbcClient.sql("""
                        UPDATE job_svc.reports
                        SET status = :status, handled_by = :handledBy, handle_note = :handleNote,
                            handled_at = now(), updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("status", status)
                .param("handledBy", handledBy)
                .param("handleNote", handleNote, Types.VARCHAR)
                .update();
    }

    // ------------------------------------------------------------------ 读取

    public Optional<Report> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM job_svc.reports WHERE id = :id")
                .param("id", id)
                .query(this::mapReport)
                .optional();
    }

    /**
     * 加行锁读取举报记录（管理端处置使用，防止并发重复处置）。
     */
    public Optional<Report> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM job_svc.reports WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapReport)
                .optional();
    }

    /**
     * 同一用户对同一职位已有的待处理举报（提交幂等用，取最新一条）。
     */
    public Optional<Report> findPendingByReporter(long jobId, long reporterUserId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM job_svc.reports "
                        + "WHERE job_id = :jobId AND reporter_user_id = :reporterUserId AND status = 'PENDING' "
                        + "ORDER BY id DESC LIMIT 1")
                .param("jobId", jobId)
                .param("reporterUserId", reporterUserId)
                .query(this::mapReport)
                .optional();
    }

    /**
     * 举报总数（status 为空时不过滤）。
     */
    public long count(String status) {
        String sql = "SELECT COUNT(*) FROM job_svc.reports" + (status != null ? " WHERE status = :status" : "");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        if (status != null) {
            spec = spec.param("status", status);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 举报分页列表（按举报时间倒序；status 为空时不过滤）。
     */
    public List<Report> list(String status, int limit, long offset) {
        String sql = "SELECT " + COLUMNS + " FROM job_svc.reports"
                + (status != null ? " WHERE status = :status" : "")
                + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("limit", limit)
                .param("offset", offset);
        if (status != null) {
            spec = spec.param("status", status);
        }
        return spec.query(this::mapReport).list();
    }

    // ------------------------------------------------------------------ 行映射

    private Report mapReport(ResultSet rs, int rowNum) throws SQLException {
        return new Report(
                rs.getLong("id"),
                rs.getLong("job_id"),
                rs.getString("job_title"),
                rs.getLong("reporter_user_id"),
                rs.getString("reason"),
                rs.getString("detail"),
                rs.getString("status"),
                rs.getObject("handled_by", Long.class),
                rs.getString("handle_note"),
                toLocal(rs.getObject("handled_at", OffsetDateTime.class)),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)),
                toLocal(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    /**
     * TIMESTAMPTZ 读取结果（UTC）统一转换为服务器所在时区偏移时间（如 +08:00）。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
