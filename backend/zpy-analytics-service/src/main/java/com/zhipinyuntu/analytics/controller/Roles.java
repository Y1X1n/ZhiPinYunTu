package com.zhipinyuntu.analytics.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

/**
 * 角色守卫（M3_CONTRACTS §2 / M1_CONTRACTS §0）：HR 接口要求 role=HR，ADMIN 接口要求 role=ADMIN，
 * 不符合返回 20003；无 Token 由 {@code AuthInterceptor} 返回 401（20001）。
 *
 * @author zhipinyuntu
 */
final class Roles {

    static final String ROLE_HR = "HR";
    static final String ROLE_ADMIN = "ADMIN";

    private Roles() {
    }

    /**
     * 要求当前登录用户为 HR，否则抛出 20003。
     */
    static AuthUser requireHr() {
        return requireRole(ROLE_HR);
    }

    /**
     * 要求当前登录用户为 ADMIN，否则抛出 20003。
     */
    static AuthUser requireAdmin() {
        return requireRole(ROLE_ADMIN);
    }

    private static AuthUser requireRole(String role) {
        AuthUser user = UserContext.require();
        if (!role.equals(user.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return user;
    }
}
