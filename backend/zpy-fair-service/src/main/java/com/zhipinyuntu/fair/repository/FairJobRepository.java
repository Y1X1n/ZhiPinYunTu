package com.zhipinyuntu.fair.repository;

import com.zhipinyuntu.fair.domain.FairJob;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 招聘会关联职位数据访问（PostgreSQL，schema {@code fair_svc}，表 {@code fair_jobs}）。
 *
 * <p>{@code UNIQUE (fair_id, job_id)} 落库；插入使用 {@code ON CONFLICT DO NOTHING} 保证重复关联幂等。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class FairJobRepository {

    private static final String COLUMNS = "id, fair_id, company_id, job_id, created_at";

    private final JdbcClient jdbcClient;

    public FairJobRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 幂等插入关联（已关联则忽略），返回受影响行数（1=新关联，0=已存在）。
     */
    public int insertIfAbsent(long fairId, long companyId, long jobId) {
        return jdbcClient.sql("""
                        INSERT INTO fair_svc.fair_jobs (fair_id, company_id, job_id)
                        VALUES (:fairId, :companyId, :jobId)
                        ON CONFLICT (fair_id, job_id) DO NOTHING
                        """)
                .param("fairId", fairId)
                .param("companyId", companyId)
                .param("jobId", jobId)
                .update();
    }

    /**
     * 解除本企业职位关联（无关联时影响 0 行，幂等）。
     */
    public int delete(long fairId, long companyId, long jobId) {
        return jdbcClient.sql("DELETE FROM fair_svc.fair_jobs "
                        + "WHERE fair_id = :fairId AND company_id = :companyId AND job_id = :jobId")
                .param("fairId", fairId)
                .param("companyId", companyId)
                .param("jobId", jobId)
                .update();
    }

    /**
     * 某招聘会全部已关联职位（公开招聘详情，按关联时间正序）。
     */
    public List<FairJob> listByFair(long fairId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM fair_svc.fair_jobs "
                        + "WHERE fair_id = :fairId ORDER BY id ASC")
                .param("fairId", fairId)
                .query(this::mapFairJob)
                .list();
    }

    /**
     * 某招聘会中本企业已关联职位（HR 视角 my-fair，按关联时间正序）。
     */
    public List<FairJob> listByFairAndCompany(long fairId, long companyId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM fair_svc.fair_jobs "
                        + "WHERE fair_id = :fairId AND company_id = :companyId ORDER BY id ASC")
                .param("fairId", fairId)
                .param("companyId", companyId)
                .query(this::mapFairJob)
                .list();
    }

    private FairJob mapFairJob(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new FairJob(
                rs.getLong("id"),
                rs.getLong("fair_id"),
                rs.getLong("company_id"),
                rs.getLong("job_id"),
                createdAt == null ? null : createdAt.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime());
    }
}
