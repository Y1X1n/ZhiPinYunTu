package com.zhipinyuntu.fair.repository;

import com.zhipinyuntu.fair.domain.FairParticipation;
import com.zhipinyuntu.fair.domain.ParticipationStatus;
import com.zhipinyuntu.fair.dto.AdminParticipationItem;
import com.zhipinyuntu.fair.dto.CompanyBrief;
import com.zhipinyuntu.fair.dto.MyFairItem;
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
 * 招聘会参展报名数据访问（PostgreSQL，schema {@code fair_svc}，表 {@code fair_companies}）。
 *
 * <p>{@code UNIQUE (fair_id, company_id)} 落库防重复报名；审核状态流转带
 * {@code WHERE status = 'PENDING'} CAS 守卫（DEV_STANDARDS §4.5）。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class FairCompanyRepository {

    private static final String COLUMNS =
            "id, fair_id, company_id, company_name, status, applied_by, reviewed_by, reject_reason, "
                    + "created_at, updated_at";

    private final JdbcClient jdbcClient;

    public FairCompanyRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<FairParticipation> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM fair_svc.fair_companies WHERE id = :id")
                .param("id", id)
                .query(this::mapParticipation)
                .optional();
    }

    /**
     * 加行锁读取报名记录（管理端审核使用）。
     */
    public Optional<FairParticipation> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM fair_svc.fair_companies WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapParticipation)
                .optional();
    }

    /**
     * 按招聘会 + 企业查询报名记录（UNIQUE (fair_id, company_id)）。
     */
    public Optional<FairParticipation> findByFairAndCompany(long fairId, long companyId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM fair_svc.fair_companies "
                        + "WHERE fair_id = :fairId AND company_id = :companyId")
                .param("fairId", fairId)
                .param("companyId", companyId)
                .query(this::mapParticipation)
                .optional();
    }

    /**
     * 新建报名记录（唯一键冲突由调用方映射 42004），返回自增 id。
     */
    public long insert(long fairId, long companyId, String companyName, Long appliedBy, String status) {
        Long id = jdbcClient.sql("""
                        INSERT INTO fair_svc.fair_companies
                            (fair_id, company_id, company_name, status, applied_by)
                        VALUES
                            (:fairId, :companyId, :companyName, :status, :appliedBy)
                        RETURNING id
                        """)
                .param("fairId", fairId)
                .param("companyId", companyId)
                .param("companyName", companyName, Types.VARCHAR)
                .param("status", status)
                .param("appliedBy", appliedBy, Types.BIGINT)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入参展报名未返回 id");
        }
        return id;
    }

    /**
     * 审核通过：PENDING → APPROVED（CAS），写 reviewed_by，清空 reject_reason。
     */
    public int markApproved(long id, long reviewerId) {
        return jdbcClient.sql("""
                        UPDATE fair_svc.fair_companies
                        SET status = 'APPROVED', reviewed_by = :reviewerId, reject_reason = NULL, updated_at = now()
                        WHERE id = :id AND status = 'PENDING'
                        """)
                .param("id", id)
                .param("reviewerId", reviewerId)
                .update();
    }

    /**
     * 审核驳回：PENDING → REJECTED（CAS），写 reviewed_by / reject_reason。
     */
    public int markRejected(long id, long reviewerId, String reason) {
        return jdbcClient.sql("""
                        UPDATE fair_svc.fair_companies
                        SET status = 'REJECTED', reviewed_by = :reviewerId, reject_reason = :reason, updated_at = now()
                        WHERE id = :id AND status = 'PENDING'
                        """)
                .param("id", id)
                .param("reviewerId", reviewerId)
                .param("reason", reason)
                .update();
    }

    /**
     * 某招聘会的参展统计：approved=APPROVED 参展企业数，pending=PENDING 待审核报名数。
     */
    public CompanyCounts countsByFair(long fairId) {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FILTER (WHERE status = 'APPROVED') AS approved_count,
                               COUNT(*) FILTER (WHERE status = 'PENDING')  AS pending_count
                        FROM fair_svc.fair_companies
                        WHERE fair_id = :fairId
                        """)
                .param("fairId", fairId)
                .query((rs, rowNum) -> new CompanyCounts(rs.getLong("approved_count"), rs.getLong("pending_count")))
                .single();
    }

    /**
     * 某招聘会已通过审核的参展企业（公开详情 companies）。
     */
    public List<CompanyBrief> listApprovedByFair(long fairId) {
        return jdbcClient.sql("SELECT company_id, company_name FROM fair_svc.fair_companies "
                        + "WHERE fair_id = :fairId AND status = 'APPROVED' ORDER BY id ASC")
                .param("fairId", fairId)
                .query((rs, rowNum) -> new CompanyBrief(rs.getLong("company_id"), rs.getString("company_name")))
                .list();
    }

    /**
     * 本企业全部报名记录总数（my-fairs）。
     */
    public long countByCompanyId(long companyId) {
        Long count = jdbcClient.sql("SELECT COUNT(*) FROM fair_svc.fair_companies WHERE company_id = :companyId")
                .param("companyId", companyId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /**
     * 本企业全部报名记录 + 招聘会概要（my-fairs），按报名时间倒序。
     */
    public List<MyFairItem> listByCompanyId(long companyId, int limit, long offset) {
        return jdbcClient.sql("""
                        SELECT f.id AS fair_id, f.title, f.type, f.start_at, f.end_at, f.location, f.online_url,
                               f.status AS fair_status, fc.status AS participation_status, fc.reject_reason
                        FROM fair_svc.fair_companies fc
                        JOIN fair_svc.job_fairs f ON f.id = fc.fair_id
                        WHERE fc.company_id = :companyId
                        ORDER BY fc.created_at DESC, fc.id DESC
                        LIMIT :limit OFFSET :offset
                        """)
                .param("companyId", companyId)
                .param("limit", limit)
                .param("offset", offset)
                .query((rs, rowNum) -> new MyFairItem(
                        rs.getLong("fair_id"),
                        rs.getString("title"),
                        rs.getString("type"),
                        toLocal(rs.getObject("start_at", OffsetDateTime.class)),
                        toLocal(rs.getObject("end_at", OffsetDateTime.class)),
                        rs.getString("location"),
                        rs.getString("online_url"),
                        rs.getString("fair_status"),
                        rs.getString("participation_status"),
                        rs.getString("reject_reason")))
                .list();
    }

    /**
     * 管理端报名审核队列总数（status 为空表示全部状态）。
     */
    public long countAdmin(String status) {
        String sql = "SELECT COUNT(*) FROM fair_svc.fair_companies"
                + (status != null ? " WHERE status = :status" : "");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        if (status != null) {
            spec = spec.param("status", status);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 管理端报名审核队列分页列表（全部 / 按状态精确过滤），联查招聘会标题，按报名时间倒序。
     */
    public List<AdminParticipationItem> listAdmin(String status, int limit, long offset) {
        String sql = "SELECT fc.id, fc.fair_id, f.title AS fair_title, fc.company_id, fc.company_name, "
                + "fc.status, fc.reject_reason, fc.created_at "
                + "FROM fair_svc.fair_companies fc "
                + "LEFT JOIN fair_svc.job_fairs f ON f.id = fc.fair_id"
                + (status != null ? " WHERE fc.status = :status" : "")
                + " ORDER BY fc.created_at DESC, fc.id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("limit", limit)
                .param("offset", offset);
        if (status != null) {
            spec = spec.param("status", status);
        }
        return spec.query((rs, rowNum) -> new AdminParticipationItem(
                rs.getLong("id"),
                rs.getLong("fair_id"),
                rs.getString("fair_title"),
                rs.getLong("company_id"),
                rs.getString("company_name"),
                rs.getString("status"),
                rs.getString("reject_reason"),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)))).list();
    }

    private FairParticipation mapParticipation(ResultSet rs, int rowNum) throws SQLException {
        return new FairParticipation(
                rs.getLong("id"),
                rs.getLong("fair_id"),
                rs.getLong("company_id"),
                rs.getString("company_name"),
                ParticipationStatus.valueOf(rs.getString("status")),
                rs.getObject("applied_by", Long.class),
                rs.getObject("reviewed_by", Long.class),
                rs.getString("reject_reason"),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)),
                toLocal(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    /**
     * TIMESTAMPTZ 读取结果为 UTC（Z），统一转换为服务器所在时区的偏移时间（如 +08:00）。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }

    /**
     * 某招聘会的参展统计计数。
     *
     * @param approved APPROVED 参展企业数
     * @param pending  待审核报名数
     */
    public record CompanyCounts(long approved, long pending) {
    }
}
