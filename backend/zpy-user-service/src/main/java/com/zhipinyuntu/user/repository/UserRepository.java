package com.zhipinyuntu.user.repository;

import com.zhipinyuntu.user.domain.User;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 用户数据访问（PostgreSQL，schema {@code user_svc}，表 {@code users}）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL，无 JPA / MyBatis）；表结构由 Flyway 管理。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class UserRepository {

    private static final String COLUMNS =
            "id, phone, password_hash, nickname, avatar_url, role, status, created_at, updated_at";

    private static final RowMapper<User> ROW_MAPPER = (rs, rowNum) -> new User(
            rs.getLong("id"),
            rs.getString("phone"),
            rs.getString("password_hash"),
            rs.getString("nickname"),
            rs.getString("avatar_url"),
            rs.getString("role"),
            rs.getString("status"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
            rs.getObject("updated_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbcClient;

    public UserRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<User> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.users WHERE id = :id")
                .param("id", id)
                .query(ROW_MAPPER)
                .optional();
    }

    public Optional<User> findByPhone(String phone) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.users WHERE phone = :phone")
                .param("phone", phone)
                .query(ROW_MAPPER)
                .optional();
    }

    public boolean existsByPhone(String phone) {
        Boolean exists = jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM user_svc.users WHERE phone = :phone)")
                .param("phone", phone)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    public boolean existsByRole(String role) {
        Boolean exists = jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM user_svc.users WHERE role = :role)")
                .param("role", role)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    /**
     * 新增用户并返回自增 id。手机号重复时由唯一约束 {@code uk_users_phone} 抛出
     * {@code DuplicateKeyException}（由 service 转换为 20006）。
     */
    public long insert(String phone, String passwordHash, String nickname, String avatarUrl,
                       String role, String status) {
        Long id = jdbcClient.sql("""
                        INSERT INTO user_svc.users (phone, password_hash, nickname, avatar_url, role, status)
                        VALUES (:phone, :passwordHash, :nickname, :avatarUrl, :role, :status)
                        RETURNING id
                        """)
                .param("phone", phone)
                .param("passwordHash", passwordHash)
                .param("nickname", nickname, Types.VARCHAR)
                .param("avatarUrl", avatarUrl, Types.VARCHAR)
                .param("role", role)
                .param("status", status)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入用户未返回 id");
        }
        return id;
    }

    public int updateProfile(long id, String nickname, String avatarUrl) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET nickname = :nickname, avatar_url = :avatarUrl, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("nickname", nickname, Types.VARCHAR)
                .param("avatarUrl", avatarUrl, Types.VARCHAR)
                .update();
    }

    public int updatePasswordHash(long id, String passwordHash) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET password_hash = :passwordHash, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("passwordHash", passwordHash)
                .update();
    }

    /**
     * 管理端用户过滤总数（ADM-USR-01）：role / status 精确过滤（null 不过滤），
     * keywordPattern 非 null 时对 phone / nickname 做 ILIKE（模式已由 service 转义并包裹 {@code %...%}）。
     */
    public long countByFilter(String role, String status, String keywordPattern) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(
                "SELECT COUNT(*) FROM user_svc.users" + filterWhere(role, status, keywordPattern));
        spec = bindFilter(spec, role, status, keywordPattern);
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 管理端用户过滤分页查询（created_at DESC，同时间按 id DESC）。注意：返回实体含 passwordHash，
     * 仅限服务内部使用，对外必须转换为不含密码哈希的 DTO。
     */
    public List<User> findByFilter(String role, String status, String keywordPattern, int limit, long offset) {
        JdbcClient.StatementSpec spec = jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.users"
                        + filterWhere(role, status, keywordPattern)
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .param("limit", limit)
                .param("offset", offset);
        spec = bindFilter(spec, role, status, keywordPattern);
        return spec.query(ROW_MAPPER).list();
    }

    /**
     * 更新账号状态（ACTIVE / DISABLED），返回受影响行数。
     */
    public int updateStatus(long id, String status) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET status = :status, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("status", status)
                .update();
    }

    private static String filterWhere(String role, String status, String keywordPattern) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (role != null) {
            where.append(" AND role = :role");
        }
        if (status != null) {
            where.append(" AND status = :status");
        }
        if (keywordPattern != null) {
            where.append(" AND (phone ILIKE :keyword ESCAPE '\\'"
                    + " OR COALESCE(nickname, '') ILIKE :keyword ESCAPE '\\')");
        }
        return where.toString();
    }

    private static JdbcClient.StatementSpec bindFilter(JdbcClient.StatementSpec spec, String role,
                                                       String status, String keywordPattern) {
        if (role != null) {
            spec = spec.param("role", role);
        }
        if (status != null) {
            spec = spec.param("status", status);
        }
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        return spec;
    }
}
