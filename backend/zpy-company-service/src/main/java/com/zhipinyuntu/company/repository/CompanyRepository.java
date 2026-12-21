package com.zhipinyuntu.company.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.QualFile;
import com.zhipinyuntu.company.dto.AuditListItem;
import org.springframework.jdbc.core.RowMapper;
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
 * 企业数据访问（PostgreSQL，schema {@code company_svc}，表 {@code companies} + 审核队列投影）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL，无 JPA / MyBatis）；表结构由 Flyway 管理；
 * {@code qual_files} 以 JSONB 存储。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class CompanyRepository {

    private static final String COLUMNS =
            "id, owner_user_id, name, credit_code, industry, scale, city, address, description, "
                    + "logo_url, qual_files, cert_status, reject_reason, submitted_at, reviewed_at, "
                    + "reviewer_id, created_at, updated_at, frozen, frozen_at, frozen_reason";

    private static final TypeReference<List<QualFile>> QUAL_FILE_LIST = new TypeReference<>() {
    };

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public CompanyRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public Optional<Company> findByOwnerUserId(long ownerUserId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.companies "
                        + "WHERE owner_user_id = :ownerUserId ORDER BY id LIMIT 1")
                .param("ownerUserId", ownerUserId)
                .query(this::mapCompany)
                .optional();
    }

    /**
     * 加行锁读取自己的公司（新建 / 更新 / 提交认证时使用，防止并发状态流转）。
     */
    public Optional<Company> findByOwnerUserIdForUpdate(long ownerUserId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.companies "
                        + "WHERE owner_user_id = :ownerUserId ORDER BY id LIMIT 1 FOR UPDATE")
                .param("ownerUserId", ownerUserId)
                .query(this::mapCompany)
                .optional();
    }

    public Optional<Company> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.companies WHERE id = :id")
                .param("id", id)
                .query(this::mapCompany)
                .optional();
    }

    /**
     * 加行锁读取公司（管理端审核操作使用）。
     */
    public Optional<Company> findByIdForUpdate(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.companies WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapCompany)
                .optional();
    }

    /**
     * 新建企业（初始状态 DRAFT），返回自增 id。
     */
    public long insert(long ownerUserId, String name, String creditCode, String industry, String scale,
                       String city, String address, String description, String logoUrl,
                       List<QualFile> qualFiles, String certStatus) {
        Long id = jdbcClient.sql("""
                        INSERT INTO company_svc.companies
                            (owner_user_id, name, credit_code, industry, scale, city, address, description,
                             logo_url, qual_files, cert_status)
                        VALUES
                            (:ownerUserId, :name, :creditCode, :industry, :scale, :city, :address, :description,
                             :logoUrl, CAST(:qualFiles AS jsonb), :certStatus)
                        RETURNING id
                        """)
                .param("ownerUserId", ownerUserId)
                .param("name", name)
                .param("creditCode", creditCode, Types.VARCHAR)
                .param("industry", industry, Types.VARCHAR)
                .param("scale", scale, Types.VARCHAR)
                .param("city", city, Types.VARCHAR)
                .param("address", address, Types.VARCHAR)
                .param("description", description, Types.VARCHAR)
                .param("logoUrl", logoUrl, Types.VARCHAR)
                .param("qualFiles", toJson(qualFiles), Types.VARCHAR)
                .param("certStatus", certStatus)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入企业未返回 id");
        }
        return id;
    }

    /**
     * 更新企业资料（仅草稿 / 已驳回状态由 service 校验）。
     */
    public int updateProfile(long id, String name, String creditCode, String industry, String scale,
                             String city, String address, String description, String logoUrl,
                             List<QualFile> qualFiles) {
        return jdbcClient.sql("""
                        UPDATE company_svc.companies
                        SET name = :name, credit_code = :creditCode, industry = :industry, scale = :scale,
                            city = :city, address = :address, description = :description, logo_url = :logoUrl,
                            qual_files = CAST(:qualFiles AS jsonb), updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("name", name)
                .param("creditCode", creditCode, Types.VARCHAR)
                .param("industry", industry, Types.VARCHAR)
                .param("scale", scale, Types.VARCHAR)
                .param("city", city, Types.VARCHAR)
                .param("address", address, Types.VARCHAR)
                .param("description", description, Types.VARCHAR)
                .param("logoUrl", logoUrl, Types.VARCHAR)
                .param("qualFiles", toJson(qualFiles), Types.VARCHAR)
                .update();
    }

    /**
     * 更新企业主页展示信息（M8_CONTRACTS §2 / HR-ENT-04，仅 APPROVED 且未冻结由 service 校验）：
     * 只更新 description / logo_url / address / scale / industry / city，不改 name / credit_code / qual_files。
     */
    public int updateHomepage(long id, String description, String logoUrl, String address, String scale,
                              String industry, String city) {
        return jdbcClient.sql("""
                        UPDATE company_svc.companies
                        SET description = :description, logo_url = :logoUrl, address = :address, scale = :scale,
                            industry = :industry, city = :city, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("description", description, Types.VARCHAR)
                .param("logoUrl", logoUrl, Types.VARCHAR)
                .param("address", address, Types.VARCHAR)
                .param("scale", scale, Types.VARCHAR)
                .param("industry", industry, Types.VARCHAR)
                .param("city", city, Types.VARCHAR)
                .update();
    }

    /**
     * 提交认证：DRAFT/REJECTED → REVIEWING，写 submitted_at、清空 reject_reason。
     */
    public int markSubmitted(long id) {
        return jdbcClient.sql("""
                        UPDATE company_svc.companies
                        SET cert_status = 'REVIEWING', submitted_at = now(), reject_reason = NULL, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .update();
    }

    /**
     * 审核通过：REVIEWING → APPROVED，写 reviewed_at / reviewer_id、清空 reject_reason。
     */
    public int markApproved(long id, long reviewerId) {
        return jdbcClient.sql("""
                        UPDATE company_svc.companies
                        SET cert_status = 'APPROVED', reviewed_at = now(), reviewer_id = :reviewerId,
                            reject_reason = NULL, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("reviewerId", reviewerId)
                .update();
    }

    /**
     * 审核驳回：REVIEWING → REJECTED，写 reject_reason / reviewed_at / reviewer_id。
     */
    public int markRejected(long id, long reviewerId, String reason) {
        return jdbcClient.sql("""
                        UPDATE company_svc.companies
                        SET cert_status = 'REJECTED', reject_reason = :reason, reviewed_at = now(),
                            reviewer_id = :reviewerId, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("reviewerId", reviewerId)
                .param("reason", reason)
                .update();
    }

    /**
     * 管理端审核队列总数（keyword 按 name 模糊匹配，pattern 已转义并带 %）。
     */
    public long countAudits(String status, String keywordPattern) {
        String sql = "SELECT COUNT(*) FROM company_svc.companies WHERE cert_status = :status"
                + (keywordPattern != null ? " AND name ILIKE :keyword ESCAPE '\\'" : "");
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql).param("status", status);
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 管理端审核队列分页列表：按提交时间倒序（未提交的排后）；M6 起附带 {@code frozen} 冻结标记。
     */
    public List<AuditListItem> listAudits(String status, String keywordPattern, int limit, long offset) {
        String sql = "SELECT id, name, credit_code, industry, scale, city, cert_status, submitted_at, "
                + "reject_reason, frozen "
                + "FROM company_svc.companies WHERE cert_status = :status"
                + (keywordPattern != null ? " AND name ILIKE :keyword ESCAPE '\\'" : "")
                + " ORDER BY submitted_at DESC NULLS LAST, id DESC LIMIT :limit OFFSET :offset";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql)
                .param("status", status)
                .param("limit", limit)
                .param("offset", offset);
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        return spec.query((rs, rowNum) -> new AuditListItem(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("credit_code"),
                rs.getString("industry"),
                rs.getString("scale"),
                rs.getString("city"),
                rs.getString("cert_status"),
                toLocal(rs.getObject("submitted_at", OffsetDateTime.class)),
                rs.getString("reject_reason"),
                rs.getBoolean("frozen"))).list();
    }

    /**
     * 冻结企业（M6_CONTRACTS §3）：置 frozen=true、frozen_at=now、frozen_reason=reason（幂等可重复）。
     */
    public int markFrozen(long id, String reason) {
        return jdbcClient.sql("""
                        UPDATE company_svc.companies
                        SET frozen = TRUE, frozen_at = now(), frozen_reason = :reason, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("reason", reason, Types.VARCHAR)
                .update();
    }

    /**
     * 解冻企业（M6_CONTRACTS §3）：置 frozen=false、清空 frozen_at / frozen_reason（幂等可重复）。
     */
    public int markUnfrozen(long id) {
        return jdbcClient.sql("""
                        UPDATE company_svc.companies
                        SET frozen = FALSE, frozen_at = NULL, frozen_reason = NULL, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .update();
    }

    private Company mapCompany(ResultSet rs, int rowNum) throws SQLException {
        return new Company(
                rs.getLong("id"),
                rs.getLong("owner_user_id"),
                rs.getString("name"),
                rs.getString("credit_code"),
                rs.getString("industry"),
                rs.getString("scale"),
                rs.getString("city"),
                rs.getString("address"),
                rs.getString("description"),
                rs.getString("logo_url"),
                parseQualFiles(rs.getString("qual_files")),
                CertStatus.valueOf(rs.getString("cert_status")),
                rs.getString("reject_reason"),
                toLocal(rs.getObject("submitted_at", OffsetDateTime.class)),
                toLocal(rs.getObject("reviewed_at", OffsetDateTime.class)),
                rs.getObject("reviewer_id", Long.class),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)),
                toLocal(rs.getObject("updated_at", OffsetDateTime.class)),
                rs.getBoolean("frozen"),
                toLocal(rs.getObject("frozen_at", OffsetDateTime.class)),
                rs.getString("frozen_reason"));
    }

    private List<QualFile> parseQualFiles(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, QUAL_FILE_LIST);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析 qual_files JSONB 失败", ex);
        }
    }

    private String toJson(List<QualFile> qualFiles) {
        if (qualFiles == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(qualFiles);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化 qual_files 失败", ex);
        }
    }

    /**
     * TIMESTAMPTZ 读取结果为 UTC（Z），统一转换为服务器所在时区的偏移时间（如 +08:00），
     * 保证响应中的时间字段为 ISO-8601 带时区字符串。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
