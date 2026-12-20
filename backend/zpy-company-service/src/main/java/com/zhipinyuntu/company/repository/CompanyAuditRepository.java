package com.zhipinyuntu.company.repository;

import com.zhipinyuntu.company.domain.CompanyAudit;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 企业认证审核记录数据访问（表 {@code company_svc.company_audits}，只追加不可改）。
 *
 * @author zhipinyuntu
 */
@Repository
public class CompanyAuditRepository {

    private static final String COLUMNS = "id, company_id, action, reason, auditor_id, created_at";

    private static final RowMapper<CompanyAudit> ROW_MAPPER = (rs, rowNum) -> {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new CompanyAudit(
                rs.getLong("id"),
                rs.getLong("company_id"),
                rs.getString("action"),
                rs.getString("reason"),
                rs.getObject("auditor_id", Long.class),
                createdAt == null ? null : createdAt.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime());
    };

    private final JdbcClient jdbcClient;

    public CompanyAuditRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public long insert(long companyId, String action, String reason, Long auditorId) {
        Long id = jdbcClient.sql("""
                        INSERT INTO company_svc.company_audits (company_id, action, reason, auditor_id)
                        VALUES (:companyId, :action, :reason, :auditorId)
                        RETURNING id
                        """)
                .param("companyId", companyId)
                .param("action", action)
                .param("reason", reason, Types.VARCHAR)
                .param("auditorId", auditorId, Types.BIGINT)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入审核记录未返回 id");
        }
        return id;
    }

    /**
     * 某企业的全部审核记录（按时间正序：提交 → 审核）。
     */
    public List<CompanyAudit> findByCompanyId(long companyId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.company_audits "
                        + "WHERE company_id = :companyId ORDER BY created_at ASC, id ASC")
                .param("companyId", companyId)
                .query(ROW_MAPPER)
                .list();
    }
}
