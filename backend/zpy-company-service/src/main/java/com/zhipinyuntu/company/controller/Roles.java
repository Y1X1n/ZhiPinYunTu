package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.AdminPermissions;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

/**
 * 角色守卫（M1_CONTRACTS §0）：HR 接口要求 role=HR，ADMIN 接口要求 role=ADMIN，不符合返回 20003。
 *
 * <p>登录态已由 {@code AuthInterceptor} 保证；本类只做角色校验并返回当前用户 uid。</p>
 *
 * @author zhipinyuntu
 */
final class Roles {

    static final String ROLE_HR = "HR";
    static final String ROLE_ADMIN = "ADMIN";

    private Roles() {
    }

    /**
     * 要求当前登录用户为 HR，返回其 uid；否则抛出 20003。
     */
    static long requireHr() {
        return requireRole(ROLE_HR);
    }

    /**
     * 要求当前登录用户为 ADMIN，返回其 uid；否则抛出 20003。
     */
    static long requireAdmin() {
        return requireRole(ROLE_ADMIN);
    }

    /**
     * 要求当前登录用户为 ADMIN 且拥有指定权限点（M7_CONTRACTS §0.3），返回其 uid；
     * 非 ADMIN 或缺少权限点抛出 20003（缺权限点消息为「无权限访问该功能」）。
     */
    static long requireAdmin(String permission) {
        return AdminPermissions.require(permission);
    }

    private static long requireRole(String role) {
        AuthUser user = UserContext.require();
        if (!role.equals(user.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return user.uid();
    }
}
