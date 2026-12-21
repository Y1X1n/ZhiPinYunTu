package com.zhipinyuntu.common.auth;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

/**
 * 管理端权限守卫（M7_CONTRACTS §0.3 / ADM-USR-03 RBAC）。
 *
 * <p>先要求 role=ADMIN（否则 20003 默认消息），再要求 Token 的 {@code perms} 声明包含权限点（否则 20003
 * 「无权限访问该功能」）；{@code permissions == null}（旧 Token / 单测构造）视为不受限，见 {@link AuthUser}。</p>
 *
 * @author zhipinyuntu
 */
public final class AdminPermissions {

    /** 管理员角色标识。 */
    public static final String ROLE_ADMIN = "ADMIN";
    /** 全部权限通配符。 */
    public static final String ALL = "*";
    /** 无权限提示。 */
    public static final String FORBIDDEN_MESSAGE = "无权限访问该功能";

    private AdminPermissions() {
    }

    /**
     * 要求当前登录用户为 ADMIN 且拥有指定权限点，返回其 uid。
     */
    public static long require(String permission) {
        return requireUser(permission).uid();
    }

    /**
     * 要求当前登录用户为 ADMIN 且拥有指定权限点，返回当前用户。
     */
    public static AuthUser requireUser(String permission) {
        AuthUser user = UserContext.require();
        requireAdminRole(user);
        if (permission != null && !permission.isBlank() && !user.hasPermission(permission)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, FORBIDDEN_MESSAGE);
        }
        return user;
    }

    /**
     * 要求当前登录用户为 ADMIN 且拥有任一指定权限点，返回其 uid。
     */
    public static long requireAny(String... permissions) {
        return requireAnyUser(permissions).uid();
    }

    /**
     * 要求当前登录用户为 ADMIN 且拥有任一指定权限点，返回当前用户。
     */
    public static AuthUser requireAnyUser(String... permissions) {
        AuthUser user = UserContext.require();
        requireAdminRole(user);
        if (permissions == null || permissions.length == 0) {
            return user;
        }
        for (String permission : permissions) {
            if (permission != null && !permission.isBlank() && user.hasPermission(permission)) {
                return user;
            }
        }
        throw new BizException(CommonErrorCode.FORBIDDEN, FORBIDDEN_MESSAGE);
    }

    private static void requireAdminRole(AuthUser user) {
        if (!ROLE_ADMIN.equals(user.role())) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
    }
}
