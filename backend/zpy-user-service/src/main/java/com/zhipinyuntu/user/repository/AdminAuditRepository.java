package com.zhipinyuntu.user.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;

/**
 * 管理审计事件数据访问（PostgreSQL，schema {@code user_svc}，表 {@code admin_audit_events}；M8 M8-4）。
 *
 * <p>与既有 {@code admin_operations}（用户启禁用 / 警告留痕）互补：记录管理员 / 角色 / 字典 / 公告 /
 * 风控配置 / 敏感词等管理端变更，供 analytics 操作日志 {@code ADMIN_OP} 来源聚合。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class AdminAuditRepository {

    private final JdbcClient jdbcClient;

    public AdminAuditRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 新增一条管理审计事件并返回自增 id。
     *
     * @param adminId  操作管理员用户 id
     * @param action   审计动作（如 ADMIN_CREATED / ROLE_UPDATED / DICT_DELETED）
     * @param targetId 目标对象 id（可空，如敏感词批量新增）
     * @param detail   明细（可空）
     * @return 审计事件 id
     */
    public long insert(long adminId, String action, Long targetId, String detail) {
        Long id = jdbcClient.sql("""
                        INSERT INTO user_svc.admin_audit_events (admin_id, action, target_id, detail)
                        VALUES (:adminId, :action, :targetId, :detail)
                        RETURNING id
                        """)
                .param("adminId", adminId)
                .param("action", action)
                .param("targetId", targetId, Types.BIGINT)
                .param("detail", detail, Types.VARCHAR)
                .query(Long.class)
                .single();
        if (id == null) {
            throw new IllegalStateException("插入管理审计事件未返回 id");
        }
        return id;
    }
}
