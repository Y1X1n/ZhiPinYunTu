package com.zhipinyuntu.user.dto;

/**
 * 新建管理员请求（POST /api/user/admin/admins，M7_CONTRACTS §1.2）。
 *
 * @param phone    手机号（必填，{@code ^1[3-9]\d{9}$}）
 * @param nickname 昵称（可选，≤64）
 * @param password 密码（必填，8-64 位）
 * @param roleId   角色 id（必填）
 * @author zhipinyuntu
 */
public record CreateAdminRequest(
        String phone,
        String nickname,
        String password,
        Long roleId
) {
}
