package com.zhipinyuntu.user.service;

import com.zhipinyuntu.user.repository.AdminAuditRepository;
import org.springframework.stereotype.Service;

/**
 * 管理审计事件写入服务（M8 M8-4）：记录管理员 / 角色 / 字典 / 公告 / 风控配置 / 敏感词等管理端变更，
 * 写入 {@code user_svc.admin_audit_events}（与 {@code admin_operations} 互补；由调用方在成功变更后同事务调用）。
 *
 * @author zhipinyuntu
 */
@Service
public class AdminAuditService {

    /** 管理员账号：创建（detail=phone={phone}, role={roleCode}）。 */
    public static final String ACTION_ADMIN_CREATED = "ADMIN_CREATED";
    /** 管理员账号：启用 / 禁用（detail=status: {old} → {new}）。 */
    public static final String ACTION_ADMIN_STATUS = "ADMIN_STATUS";
    /** 管理员账号：修改角色（detail=role: {oldCode} → {newCode}）。 */
    public static final String ACTION_ADMIN_ROLE_CHANGED = "ADMIN_ROLE_CHANGED";
    /** 管理员账号：重置密码。 */
    public static final String ACTION_ADMIN_PASSWORD_RESET = "ADMIN_PASSWORD_RESET";
    /** 角色权限：新建角色。 */
    public static final String ACTION_ROLE_CREATED = "ROLE_CREATED";
    /** 角色权限：修改角色。 */
    public static final String ACTION_ROLE_UPDATED = "ROLE_UPDATED";
    /** 角色权限：删除角色。 */
    public static final String ACTION_ROLE_DELETED = "ROLE_DELETED";
    /** 数据字典：新增。 */
    public static final String ACTION_DICT_CREATED = "DICT_CREATED";
    /** 数据字典：修改。 */
    public static final String ACTION_DICT_UPDATED = "DICT_UPDATED";
    /** 数据字典：删除。 */
    public static final String ACTION_DICT_DELETED = "DICT_DELETED";
    /** 公告管理：新建。 */
    public static final String ACTION_ANNOUNCEMENT_CREATED = "ANNOUNCEMENT_CREATED";
    /** 公告管理：修改。 */
    public static final String ACTION_ANNOUNCEMENT_UPDATED = "ANNOUNCEMENT_UPDATED";
    /** 公告管理：删除。 */
    public static final String ACTION_ANNOUNCEMENT_DELETED = "ANNOUNCEMENT_DELETED";
    /** 风控规则：更新配置。 */
    public static final String ACTION_RISK_CONFIG_UPDATED = "RISK_CONFIG_UPDATED";
    /** 敏感词库：新增。 */
    public static final String ACTION_SENSITIVE_WORD_CREATED = "SENSITIVE_WORD_CREATED";
    /** 敏感词库：修改。 */
    public static final String ACTION_SENSITIVE_WORD_UPDATED = "SENSITIVE_WORD_UPDATED";
    /** 敏感词库：删除。 */
    public static final String ACTION_SENSITIVE_WORD_DELETED = "SENSITIVE_WORD_DELETED";
    /** 敏感词库：批量新增。 */
    public static final String ACTION_SENSITIVE_WORDS_BATCH = "SENSITIVE_WORDS_BATCH";

    private final AdminAuditRepository adminAuditRepository;

    public AdminAuditService(AdminAuditRepository adminAuditRepository) {
        this.adminAuditRepository = adminAuditRepository;
    }

    /**
     * 写入一条管理审计事件。
     *
     * @param adminId  操作管理员用户 id
     * @param action   审计动作（见本类常量）
     * @param targetId 目标对象 id（可空）
     * @param detail   明细（可空）
     */
    public void record(long adminId, String action, Long targetId, String detail) {
        adminAuditRepository.insert(adminId, action, targetId, detail);
    }
}
