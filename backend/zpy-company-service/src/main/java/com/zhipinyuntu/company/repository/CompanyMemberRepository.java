package com.zhipinyuntu.company.repository;

import com.zhipinyuntu.company.domain.CompanyMember;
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
 * 企业成员数据访问（PostgreSQL，schema {@code company_svc}，表 {@code company_members}；M5_CONTRACTS §1.2）。
 *
 * @author zhipinyuntu
 */
@Repository
public class CompanyMemberRepository {

    private static final String COLUMNS = "id, company_id, user_id, phone, nickname, created_at";

    private final JdbcClient jdbcClient;

    public CompanyMemberRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<CompanyMember> findByCompanyIdAndUserId(long companyId, long userId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.company_members "
                        + "WHERE company_id = :companyId AND user_id = :userId")
                .param("companyId", companyId)
                .param("userId", userId)
                .query(this::mapMember)
                .optional();
    }

    /**
     * 查询用户作为成员加入的第一条记录（按 id 升序；用于「我的公司」/成员身份判定）。
     */
    public Optional<CompanyMember> findFirstByUserId(long userId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.company_members "
                        + "WHERE user_id = :userId ORDER BY id LIMIT 1")
                .param("userId", userId)
                .query(this::mapMember)
                .optional();
    }

    public boolean existsByUserId(long userId) {
        Boolean exists = jdbcClient.sql(
                        "SELECT EXISTS (SELECT 1 FROM company_svc.company_members WHERE user_id = :userId)")
                .param("userId", userId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    public boolean existsByCompanyIdAndUserId(long companyId, long userId) {
        Boolean exists = jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM company_svc.company_members "
                        + "WHERE company_id = :companyId AND user_id = :userId)")
                .param("companyId", companyId)
                .param("userId", userId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    /**
     * 企业成员列表（按加入时间升序）。
     */
    public List<CompanyMember> findByCompanyId(long companyId) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM company_svc.company_members "
                        + "WHERE company_id = :companyId ORDER BY created_at ASC, id ASC")
                .param("companyId", companyId)
                .query(this::mapMember)
                .list();
    }

    /**
     * 新增企业成员并返回记录（含 created_at）；重复加入时由唯一约束
     * {@code (company_id, user_id)} 抛出 {@code DuplicateKeyException}（由 service 转换为 30010）。
     */
    public CompanyMember insert(long companyId, long userId, String phone, String nickname) {
        return jdbcClient.sql("""
                        INSERT INTO company_svc.company_members (company_id, user_id, phone, nickname)
                        VALUES (:companyId, :userId, :phone, :nickname)
                        RETURNING id, company_id, user_id, phone, nickname, created_at
                        """)
                .param("companyId", companyId)
                .param("userId", userId)
                .param("phone", phone, Types.VARCHAR)
                .param("nickname", nickname, Types.VARCHAR)
                .query(this::mapMember)
                .single();
    }

    /**
     * 删除企业成员，返回受影响行数（0 表示成员不存在）。
     */
    public int deleteByCompanyIdAndUserId(long companyId, long userId) {
        return jdbcClient.sql("DELETE FROM company_svc.company_members "
                        + "WHERE company_id = :companyId AND user_id = :userId")
                .param("companyId", companyId)
                .param("userId", userId)
                .update();
    }

    private CompanyMember mapMember(ResultSet rs, int rowNum) throws SQLException {
        return new CompanyMember(
                rs.getLong("id"),
                rs.getLong("company_id"),
                rs.getLong("user_id"),
                rs.getString("phone"),
                rs.getString("nickname"),
                toLocal(rs.getObject("created_at", OffsetDateTime.class)));
    }

    /**
     * TIMESTAMPTZ 读取结果为 UTC（Z），统一转换为服务器所在时区的偏移时间（如 +08:00）。
     */
    private static OffsetDateTime toLocal(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
