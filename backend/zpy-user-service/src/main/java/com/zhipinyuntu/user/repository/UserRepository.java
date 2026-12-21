package com.zhipinyuntu.user.repository;

import com.zhipinyuntu.user.domain.User;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 用户数据访问（PostgreSQL，schema {@code user_svc}，表 {@code users}）。
 *
 * <p>使用 Spring {@link JdbcClient}（参数化 SQL，无 JPA / MyBatis）；表结构由 Flyway 管理。
 * M7 ADM-USR-03：{@code admin_role_id} 列（仅 ADMIN 使用）与管理员过滤查询。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class UserRepository {

    private static final String COLUMNS =
            "id, phone, password_hash, nickname, avatar_url, role, status, admin_role_id, email, deactivated_at,"
                    + " created_at, updated_at";

    private static final RowMapper<User> ROW_MAPPER = (rs, rowNum) -> new User(
            rs.getLong("id"),
            rs.getString("phone"),
            rs.getString("password_hash"),
            rs.getString("nickname"),
            rs.getString("avatar_url"),
            rs.getString("role"),
            rs.getString("status"),
            rs.getObject("admin_role_id", Long.class),
            rs.getString("email"),
            toInstant(rs.getObject("deactivated_at", OffsetDateTime.class)),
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

    /**
     * 按邮箱查询用户（M8 找回密码）：大小写不敏感匹配（唯一索引 {@code uk_users_email_lower}）。
     */
    public Optional<User> findByEmail(String email) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.users WHERE lower(email) = lower(:email)")
                .param("email", email)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * 邮箱是否已被除 {@code excludeId} 以外的用户占用（M8 绑定 / 修改邮箱 → 21010）。
     */
    public boolean existsByEmailExcludingId(String email, long excludeId) {
        Boolean exists = jdbcClient.sql("""
                        SELECT EXISTS (
                            SELECT 1 FROM user_svc.users
                            WHERE lower(email) = lower(:email) AND id <> :excludeId
                        )
                        """)
                .param("email", email)
                .param("excludeId", excludeId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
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
     * 新增普通用户（{@code admin_role_id = null}），等价于
     * {@code insert(phone, passwordHash, nickname, avatarUrl, role, status, null)}。
     */
    public long insert(String phone, String passwordHash, String nickname, String avatarUrl,
                       String role, String status) {
        return insert(phone, passwordHash, nickname, avatarUrl, role, status, null);
    }

    /**
     * 新增用户并返回自增 id（M7：可同时绑定管理员角色）。手机号重复时由唯一约束 {@code uk_users_phone} 抛出
     * {@code DuplicateKeyException}（由 service 转换为 20006）。
     */
    public long insert(String phone, String passwordHash, String nickname, String avatarUrl,
                       String role, String status, Long adminRoleId) {
        Long id = jdbcClient.sql("""
                        INSERT INTO user_svc.users
                            (phone, password_hash, nickname, avatar_url, role, status, admin_role_id)
                        VALUES (:phone, :passwordHash, :nickname, :avatarUrl, :role, :status, :adminRoleId)
                        RETURNING id
                        """)
                .param("phone", phone)
                .param("passwordHash", passwordHash)
                .param("nickname", nickname, Types.VARCHAR)
                .param("avatarUrl", avatarUrl, Types.VARCHAR)
                .param("role", role)
                .param("status", status)
                .param("adminRoleId", adminRoleId, Types.BIGINT)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入用户未返回 id");
        }
        return id;
    }

    /**
     * 更新个人资料（昵称 / 头像 / 邮箱；M8 扩展），邮箱重复时由唯一索引 {@code uk_users_email_lower}
     * 抛出 {@code DuplicateKeyException}（由 service 转换为 21010）。
     */
    public int updateProfile(long id, String nickname, String avatarUrl, String email) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET nickname = :nickname, avatar_url = :avatarUrl, email = :email, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("nickname", nickname, Types.VARCHAR)
                .param("avatarUrl", avatarUrl, Types.VARCHAR)
                .param("email", email, Types.VARCHAR)
                .update();
    }

    /**
     * 仅更新头像地址（M8 头像上传）。
     */
    public int updateAvatar(long id, String avatarUrl) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET avatar_url = :avatarUrl, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("avatarUrl", avatarUrl, Types.VARCHAR)
                .update();
    }

    /**
     * 更换手机号（M8）；手机号被占用时由唯一约束 {@code uk_users_phone} 抛出
     * {@code DuplicateKeyException}（由 service 转换为 20006）。
     */
    public int updatePhone(long id, String phone) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET phone = :phone, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("phone", phone)
                .update();
    }

    /**
     * 账号注销（M8）：置 DISABLED、记录 deactivated_at、手机号匿名化为 {@code del_{id}_{epochMillis}}、
     * 昵称置「已注销用户」、清空头像与邮箱、写入随机密码哈希。
     */
    public int deactivate(long id, String anonymizedPhone, String randomPasswordHash) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET status = 'DISABLED',
                            deactivated_at = now(),
                            phone = :phone,
                            nickname = '已注销用户',
                            avatar_url = NULL,
                            email = NULL,
                            password_hash = :passwordHash,
                            updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("phone", anonymizedPhone)
                .param("passwordHash", randomPasswordHash)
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
     * 更新管理员的角色绑定（M7 ADM-USR-02），返回受影响行数。
     */
    public int updateAdminRole(long id, Long adminRoleId) {
        return jdbcClient.sql("""
                        UPDATE user_svc.users
                        SET admin_role_id = :adminRoleId, updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("adminRoleId", adminRoleId, Types.BIGINT)
                .update();
    }

    /**
     * 统计引用指定角色的 ADMIN 账号数（角色删除前校验，M7 ADM-USR-03）。
     */
    public long countByRole(long adminRoleId) {
        Long count = jdbcClient.sql("""
                        SELECT COUNT(*) FROM user_svc.users
                        WHERE role = 'ADMIN' AND admin_role_id = :adminRoleId
                        """)
                .param("adminRoleId", adminRoleId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /**
     * 按角色分组统计 ADMIN 账号数（角色列表 userCount）：返回 admin_role_id → 管理员数。
     */
    public Map<Long, Long> countByRoleGroup() {
        Map<Long, Long> counts = new HashMap<>();
        jdbcClient.sql("""
                        SELECT admin_role_id, COUNT(*) AS cnt FROM user_svc.users
                        WHERE role = 'ADMIN' AND admin_role_id IS NOT NULL
                        GROUP BY admin_role_id
                        """)
                .query((rs, rowNum) -> Map.entry(rs.getLong("admin_role_id"), rs.getLong("cnt")))
                .list()
                .forEach(entry -> counts.put(entry.getKey(), entry.getValue()));
        return counts;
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
     * 管理员账号过滤总数（M7 ADM-USR-02）：仅 role=ADMIN；status / roleId 精确过滤（null 不过滤），
     * keywordPattern 非 null 时对 phone / nickname 做 ILIKE。
     */
    public long countAdmins(String status, Long roleId, String keywordPattern) {
        JdbcClient.StatementSpec spec = jdbcClient.sql(
                "SELECT COUNT(*) FROM user_svc.users" + adminFilterWhere(status, roleId, keywordPattern));
        spec = bindAdminFilter(spec, status, roleId, keywordPattern);
        Long count = spec.query(Long.class).single();
        return count == null ? 0L : count;
    }

    /**
     * 管理员账号过滤分页查询（仅 role=ADMIN；created_at DESC，同时间按 id DESC）。
     */
    public List<User> findAdmins(String status, Long roleId, String keywordPattern, int limit, long offset) {
        JdbcClient.StatementSpec spec = jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.users"
                        + adminFilterWhere(status, roleId, keywordPattern)
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .param("limit", limit)
                .param("offset", offset);
        spec = bindAdminFilter(spec, status, roleId, keywordPattern);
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

    private static Instant toInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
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

    private static String adminFilterWhere(String status, Long roleId, String keywordPattern) {
        StringBuilder where = new StringBuilder(" WHERE role = 'ADMIN'");
        if (status != null) {
            where.append(" AND status = :status");
        }
        if (roleId != null) {
            where.append(" AND admin_role_id = :roleId");
        }
        if (keywordPattern != null) {
            where.append(" AND (phone ILIKE :keyword ESCAPE '\\'"
                    + " OR COALESCE(nickname, '') ILIKE :keyword ESCAPE '\\')");
        }
        return where.toString();
    }

    private static JdbcClient.StatementSpec bindAdminFilter(JdbcClient.StatementSpec spec, String status,
                                                            Long roleId, String keywordPattern) {
        if (status != null) {
            spec = spec.param("status", status);
        }
        if (roleId != null) {
            spec = spec.param("roleId", roleId);
        }
        if (keywordPattern != null) {
            spec = spec.param("keyword", keywordPattern);
        }
        return spec;
    }
}
