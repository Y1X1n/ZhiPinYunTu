package com.zhipinyuntu.user.dto;

/**
 * 管理员重置密码请求（POST /api/user/admin/admins/{id}/reset-password，M7_CONTRACTS §1.2）。
 *
 * @param newPassword 新密码（8-64 位）
 * @author zhipinyuntu
 */
public record ResetAdminPasswordRequest(String newPassword) {
}
