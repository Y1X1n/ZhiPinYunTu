package com.zhipinyuntu.user.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.user.domain.AdminRole;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 管理员角色数据访问（PostgreSQL，schema {@code user_svc}，表 {@code admin_roles}；M7 ADM-USR-03）。
 *
 * <p>{@code permissions} 为 JSONB 列，读写通过 Jackson 与 {@code List<String>} 互转。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class AdminRoleRepository {

    private static final String COLUMNS =
            "id, code, name, description, permissions, builtin, created_at, updated_at";

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final RowMapper<AdminRole> rowMapper;

    public AdminRoleRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.rowMapper = (rs, rowNum) -> new AdminRole(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("description"),
                parsePermissions(rs.getString("permissions")),
                rs.getBoolean("builtin"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    public Optional<AdminRole> findById(long id) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.admin_roles WHERE id = :id")
                .param("id", id)
                .query(rowMapper)
                .optional();
    }

    public Optional<AdminRole> findByCode(String code) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM user_svc.admin_roles WHERE code = :code")
                .param("code", code)
                .query(rowMapper)
                .optional();
    }

    /**
     * 全部角色：排序 builtin DESC, id ASC（内置角色在前）。
     */
    public List<AdminRole> findAll() {
        return jdbcClient.sql("SELECT " + COLUMNS
                        + " FROM user_svc.admin_roles ORDER BY builtin DESC, id ASC")
                .query(rowMapper)
                .list();
    }

    /**
     * 新增角色（builtin 固定 false）并返回完整实体。
     */
    public AdminRole insert(String code, String name, String description, List<String> permissions) {
        return jdbcClient.sql("""
                        INSERT INTO user_svc.admin_roles (code, name, description, permissions, builtin)
                        VALUES (:code, :name, :description, CAST(:permissions AS jsonb), FALSE)
                        RETURNING id, code, name, description, permissions, builtin, created_at, updated_at
                        """)
                .param("code", code)
                .param("name", name)
                .param("description", description, Types.VARCHAR)
                .param("permissions", writePermissions(permissions))
                .query(rowMapper)
                .single();
    }

    /**
     * 更新角色名称 / 描述 / 权限（code 不可改），返回更新后的实体。
     */
    public Optional<AdminRole> update(long id, String name, String description, List<String> permissions) {
        return jdbcClient.sql("""
                        UPDATE user_svc.admin_roles
                        SET name = :name, description = :description,
                            permissions = CAST(:permissions AS jsonb), updated_at = now()
                        WHERE id = :id
                        RETURNING id, code, name, description, permissions, builtin, created_at, updated_at
                        """)
                .param("id", id)
                .param("name", name)
                .param("description", description, Types.VARCHAR)
                .param("permissions", writePermissions(permissions))
                .query(rowMapper)
                .optional();
    }

    public int delete(long id) {
        return jdbcClient.sql("DELETE FROM user_svc.admin_roles WHERE id = :id")
                .param("id", id)
                .update();
    }

    private List<String> parsePermissions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> permissions = objectMapper.readValue(json, STRING_LIST);
            return permissions == null ? List.of() : permissions;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("管理员角色 permissions 解析失败", ex);
        }
    }

    private String writePermissions(List<String> permissions) {
        try {
            return objectMapper.writeValueAsString(permissions == null ? List.of() : permissions);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("管理员角色 permissions 序列化失败", ex);
        }
    }
}
