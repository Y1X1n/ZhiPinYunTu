package com.zhipinyuntu.user.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;

/**
 * 管理端操作留痕数据访问（PostgreSQL，schema {@code user_svc}，表 {@code admin_operations}；M4_CONTRACTS §3.1）。
 *
 * <p>只追加不可改：管理端成功变更用户状态时写入一条记录（{@code USER_ENABLED} / {@code USER_DISABLED}）。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class AdminOperationRepository {

    /** 操作类型：启用用户（ACTIVE）。 */
    public static final String ACTION_USER_ENABLED = "USER_ENABLED";
    /** 操作类型：禁用用户（DISABLED）。 */
    public static final String ACTION_USER_DISABLED = "USER_DISABLED";
    /** 操作类型：平台警告用户（M8）。 */
    public static final String ACTION_USER_WARNED = "USER_WARNED";

    private final JdbcClient jdbcClient;

    public AdminOperationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 新增一条管理端操作记录并返回自增 id。
     *
     * @param adminId      操作管理员用户 id
     * @param targetUserId 被操作用户 id
     * @param action       {@link #ACTION_USER_ENABLED} / {@link #ACTION_USER_DISABLED}
     * @param detail       操作明细（如 {@code status: ACTIVE → DISABLED}），可为 null
     * @return 操作记录 id
     */
    public long insert(long adminId, long targetUserId, String action, String detail) {
        Long id = jdbcClient.sql("""
                        INSERT INTO user_svc.admin_operations (admin_id, target_user_id, action, detail)
                        VALUES (:adminId, :targetUserId, :action, :detail)
                        RETURNING id
                        """)
                .param("adminId", adminId)
                .param("targetUserId", targetUserId)
                .param("action", action)
                .param("detail", detail, Types.VARCHAR)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入管理端操作记录未返回 id");
        }
        return id;
    }
}
