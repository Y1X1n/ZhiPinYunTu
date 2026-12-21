package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AdminPermissions;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

/**
 * 角色守卫（M1_CONTRACTS §0 / M7_CONTRACTS §0.3）：管理端接口要求 role=ADMIN，不符合返回 20003。
 *
 * <p>登录态已由 {@code AuthInterceptor} 保证；本类只做角色 / 权限点校验并返回当前用户或 uid。
 * 带权限点的重载委托 {@link AdminPermissions}：ADMIN 但缺少权限点时抛出 20003「无权限访问该功能」；
 * 未携带 {@code perms} 的旧 Token / 单测构造（permissions = null）视为不受限。</p>
 *
 * @author zhipinyuntu
 */
final class Roles {

    static final String ROLE_ADMIN = "ADMIN";

    private Roles() {
    }

    /**
     * 要求当前登录用户为 ADMIN（不校验权限点），返回其 uid；否则抛出 20003。
     */
    static long requireAdmin() {
        return requireAdminUser().uid();
    }

    /**
     * 要求当前登录用户为 ADMIN 且拥有指定权限点，返回其 uid；非 ADMIN 或无权限均抛出 20003。
     */
    static long requireAdmin(String permission) {
        return AdminPermissions.require(permission);
    }

    /**
     * 要求当前登录用户为 ADMIN（不校验权限点），返回当前 {@link AuthUser}（如 {@code /admin/me}）。
     */
    static AuthUser requireAdminUser() {
        AuthUser user = UserContext.require();
        if (!ROLE_ADMIN.equals(user.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return user;
    }

    /**
     * 要求当前登录用户为 ADMIN 且拥有指定权限点，返回当前 {@link AuthUser}。
     */
    static AuthUser requireAdminUser(String permission) {
        return AdminPermissions.requireUser(permission);
    }
}
