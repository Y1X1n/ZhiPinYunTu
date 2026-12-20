package com.zhipinyuntu.job.repository;

import com.zhipinyuntu.job.dto.FavoriteJobItem;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 职位收藏数据访问（PostgreSQL，schema {@code job_svc}，表 {@code job_favorites}；M4_CONTRACTS §1，JS-JOB-07）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL）；时间字段统一转换为服务器时区偏移时间（如 +08:00）输出。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class FavoriteRepository {

    private final JdbcClient jdbcClient;

    public FavoriteRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    // ------------------------------------------------------------------ 写入

    /**
     * 幂等新增收藏：已存在（user_id, job_id）时冲突忽略，返回实际插入行数（1 新增 / 0 已收藏）。
     */
    public int insertIgnore(long userId, long jobId) {
        return jdbcClient.sql("""
                        INSERT INTO job_svc.job_favorites (user_id, job_id)
                        VALUES (:userId, :jobId)
                        ON CONFLICT (user_id, job_id) DO NOTHING
                        """)
                .param("userId", userId)
                .param("jobId", jobId)
                .update();
    }

    /**
     * 幂等删除收藏，返回实际删除行数（0 表示原本未收藏）。
     */
    public int delete(long userId, long jobId) {
        return jdbcClient.sql("DELETE FROM job_svc.job_favorites WHERE user_id = :userId AND job_id = :jobId")
                .param("userId", userId)
                .param("jobId", jobId)
                .update();
    }

    // ------------------------------------------------------------------ 读取

    /**
     * 用户收藏总数（分页 total；契约要求为收藏总数）。
     */
    public long countByUser(long userId) {
        Long count = jdbcClient.sql("SELECT COUNT(*) FROM job_svc.job_favorites WHERE user_id = :userId")
                .param("userId", userId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /**
     * 用户收藏分页列表：JOIN 职位当前数据（含已下线职位，status 原样返回），按收藏时间倒序。
     */
    public List<FavoriteJobItem> listByUser(long userId, int limit, long offset) {
        return jdbcClient.sql("""
                        SELECT j.id, j.title, j.company_id, j.company_name, j.city, j.category, j.work_type,
                               j.salary_min, j.salary_max, j.salary_negotiable, j.experience, j.education,
                               j.status, f.created_at AS favorited_at
                        FROM job_svc.job_favorites f
                        JOIN job_svc.jobs j ON j.id = f.job_id
                        WHERE f.user_id = :userId
                        ORDER BY f.created_at DESC, f.id DESC
                        LIMIT :limit OFFSET :offset
                        """)
                .param("userId", userId)
                .param("limit", limit)
                .param("offset", offset)
                .query(this::mapFavoriteJob)
                .list();
    }

    // ------------------------------------------------------------------ 行映射

    private FavoriteJobItem mapFavoriteJob(ResultSet rs, int rowNum) throws SQLException {
        return new FavoriteJobItem(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getLong("company_id"),
                rs.getString("company_name"),
                rs.getString("city"),
                rs.getString("category"),
                rs.getString("work_type"),
                rs.getObject("salary_min", Integer.class),
                rs.getObject("salary_max", Integer.class),
                rs.getBoolean("salary_negotiable"),
                rs.getString("experience"),
                rs.getString("education"),
                rs.getString("status"),
                toLocal(rs.getObject("favorited_at", OffsetDateTime.class)));
    }

    /**
     * TIMESTAMPTZ 读取结果（UTC）统一转换为服务器所在时区偏移时间（如 +08:00）。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
