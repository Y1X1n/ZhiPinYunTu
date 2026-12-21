package com.zhipinyuntu.user.dto;

/**
 * 修改管理员角色请求（POST /api/user/admin/admins/{id}/role，M7_CONTRACTS §1.2）。
 *
 * @param roleId 目标角色 id（必填）
 * @author zhipinyuntu
 */
public record UpdateAdminAccountRoleRequest(Long roleId) {
}
