package com.zhipinyuntu.fair.repository;

import com.zhipinyuntu.fair.domain.FairStatus;
import com.zhipinyuntu.fair.domain.FairType;
import com.zhipinyuntu.fair.domain.JobFair;
import com.zhipinyuntu.fair.dto.FairAdminResponse;
import com.zhipinyuntu.fair.dto.FairListItem;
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
 * 招聘会数据访问（PostgreSQL，schema {@code fair_svc}，表 {@code job_fairs}）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL，无 JPA / MyBatis）；表结构由 Flyway 管理。
 * 状态流转一律带 {@code WHERE status = :expectedStatus} CAS 守卫（DEV_STANDARDS §4.5）。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class FairRepository {

    private static final String COLUMNS =
            "id, title, type, start_at, end_at, location, online_url, description, cover_url, "
                    + "status, created_by, created_at, updated_at";

    private final JdbcClient jdbcClient;

    public FairRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 新建招聘会（调用方指定初始状态，契约中管理端新建为 DRAFT），返回自增 id。
     */
    public long insert(String title, String type, OffsetDateTime startAt, OffsetDateTime endAt, String location,
                       String onlineUrl, String description, String coverUrl, String status, Long createdBy) {
        Long id = jdbcClient.sql("""
                        INSERT INTO fair_svc.job_fairs
                            (title, type, start_at, end_at, location, online_url, description, cover_url,
                             status, created_by)
                        VALUES
                            (:title, :type, :startAt, :endAt, :location, :onlineUrl, :description, :coverUrl,
                             :status, :createdBy)
                        RETURNING id
                        """)
                .param("title", title)
                .param("type", type)
                .param("startAt", startAt)
                .param("endAt", endAt)
                .param("location", location, Types.VARCHAR)
                .param("onlineUrl", onlineUrl, Types.VARCHAR)
                .param("description", description, Types.VARCHAR)
                .param("coverUrl", coverUrl, Types.VARCHAR)
                .param("status", status)
                .param("createdBy", createdBy, Types.BIGINT)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入招聘会未返回 id");
        }
        return id;
    }

    public Optional<JobFair> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM fair_svc.job_fairs WHERE id = :id")
                .param("id", id)
                .query(this::mapFair)
                .optional();
    }

    /**
     * 加行锁读取招聘会（状态流转 / 编辑时使用，防止并发状态变更）。
     */
    public Optional<JobFair> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM fair_svc.job_fairs WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapFair)
                .optional();
    }

    /**
     * 更新招聘会字段（仅 DRAFT / PUBLISHED 由 service 校验；整体覆盖可选字段）。
     */
    public int update(long id, String title, String type, OffsetDateTime startAt, OffsetDateTime endAt,
                      String location, String onlineUrl, String description, String coverUrl) {
        return jdbcClient.sql("""
                        UPDATE fair_svc.job_fairs
                        SET title = :title, type = :type, start_at = :startAt, end_at = :endAt,
                            location = :location, online_url = :onlineUrl, description = :description,
                            cover_url = :coverUrl, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("title", title)
                .param("type", type)
                .param("startAt", startAt)
                .param("endAt", endAt)
                .param("location", location, Types.VARCHAR)
                .param("onlineUrl", onlineUrl, Types.VARCHAR)
                .param("description", description, Types.VARCHAR)
                .param("coverUrl", coverUrl, Types.VARCHAR)
                .update();
    }

    /**
     * 状态流转（CAS：仅当当前状态为 expectedStatus 时更新为 newStatus）。
     *
     * @return 受影响行数（0 表示状态已变化 / 并发冲突）
     */
    public int updateStatus(long id, String expectedStatus, String newStatus) {
        return jdbcClient.sql("""
                        UPDATE fair_svc.job_fairs
                        SET status = :newStatus, updated_at = now()
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("id", id)
                .param("expectedStatus", expectedStatus)
                .param("newStatus", newStatus)
                .update();
    }

    /**
     * 公开招聘会总数（仅 PUBLISHED；type 为空表示不过滤类型）。
     */
    public long countPublished(String type) {
        String sql = "SELECT COUNT(*) FROM fair_svc.job_fairs WHERE status = 'PUBLISHED'"
                + (type != null ? " AND type = :type" : "");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        if (type != null) {
            spec = spec.param("type", type);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 公开招聘会分页列表：仅 PUBLISHED，start_at DESC；companyCount=APPROVED 参展企业数。
     */
    public List<FairListItem> listPublished(String type, int limit, long offset) {
        String sql = "SELECT f.id, f.title, f.type, f.start_at, f.end_at, f.location, f.online_url, "
                + "f.description, f.cover_url, "
                + "(SELECT COUNT(*) FROM fair_svc.fair_companies fc WHERE fc.fair_id = f.id AND fc.status = 'APPROVED') "
                + "AS company_count "
                + "FROM fair_svc.job_fairs f WHERE f.status = 'PUBLISHED'"
                + (type != null ? " AND f.type = :type" : "")
                + " ORDER BY f.start_at DESC, f.id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("limit", limit)
                .param("offset", offset);
        if (type != null) {
            spec = spec.param("type", type);
        }
        return spec.query((rs, rowNum) -> new FairListItem(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getString("type"),
                toLocal(rs.getObject("start_at", OffsetDateTime.class)),
                toLocal(rs.getObject("end_at", OffsetDateTime.class)),
                rs.getString("location"),
                rs.getString("online_url"),
                rs.getString("description"),
                rs.getString("cover_url"),
                rs.getLong("company_count"))).list();
    }

    /**
     * 管理端招聘会总数（status 为空表示全部状态）。
     */
    public long countAdmin(String status) {
        String sql = "SELECT COUNT(*) FROM fair_svc.job_fairs"
                + (status != null ? " WHERE status = :status" : "");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        if (status != null) {
            spec = spec.param("status", status);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 管理端招聘会分页列表（全部状态 / 按状态精确过滤），含 companyCount（APPROVED）与 pendingCount（PENDING）。
     */
    public List<FairAdminResponse> listAdmin(String status, int limit, long offset) {
        String sql = "SELECT f.id, f.title, f.type, f.start_at, f.end_at, f.location, f.online_url, "
                + "f.description, f.cover_url, f.status, f.created_at, f.updated_at, "
                + "(SELECT COUNT(*) FROM fair_svc.fair_companies fc WHERE fc.fair_id = f.id AND fc.status = 'APPROVED') "
                + "AS company_count, "
                + "(SELECT COUNT(*) FROM fair_svc.fair_companies fc WHERE fc.fair_id = f.id AND fc.status = 'PENDING') "
                + "AS pending_count "
                + "FROM fair_svc.job_fairs f"
                + (status != null ? " WHERE f.status = :status" : "")
                + " ORDER BY f.created_at DESC, f.id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("limit", limit)
                .param("offset", offset);
        if (status != null) {
            spec = spec.param("status", status);
        }
        return spec.query((rs, rowNum) -> new FairAdminResponse(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getString("type"),
                toLocal(rs.getObject("start_at", OffsetDateTime.class)),
                toLocal(rs.getObject("end_at", OffsetDateTime.class)),
                rs.getString("location"),
                rs.getString("online_url"),
                rs.getString("description"),
                rs.getString("cover_url"),
                rs.getString("status"),
                rs.getLong("company_count"),
                rs.getLong("pending_count"),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)),
                toLocal(rs.getObject("updated_at", OffsetDateTime.class)))).list();
    }

    private JobFair mapFair(ResultSet rs, int rowNum) throws SQLException {
        return new JobFair(
                rs.getLong("id"),
                rs.getString("title"),
                FairType.valueOf(rs.getString("type")),
                toLocal(rs.getObject("start_at", OffsetDateTime.class)),
                toLocal(rs.getObject("end_at", OffsetDateTime.class)),
                rs.getString("location"),
                rs.getString("online_url"),
                rs.getString("description"),
                rs.getString("cover_url"),
                FairStatus.valueOf(rs.getString("status")),
                rs.getObject("created_by", Long.class),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)),
                toLocal(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    /**
     * TIMESTAMPTZ 读取结果为 UTC（Z），统一转换为服务器所在时区的偏移时间（如 +08:00），
     * 保证响应中的时间字段为 ISO-8601 带时区字符串。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
