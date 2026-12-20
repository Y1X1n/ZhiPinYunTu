package com.zhipinyuntu.user.repository;

import com.zhipinyuntu.user.domain.User;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.OffsetDateTime;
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
}
