package com.zhipinyuntu.common.auth;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

/**
 * 当前请求的已认证用户上下文（ThreadLocal）。
 *
 * <p>由 {@link AuthInterceptor} 在请求进入时写入、请求结束时清理；业务代码通过
 * {@link #get()} / {@link #require()} 获取当前登录用户。</p>
 *
 * @author zhipinyuntu
 */
public final class UserContext {

    private static final ThreadLocal<AuthUser> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    /**
     * 当前登录用户；未登录（或 @PublicApi 接口）返回 {@code null}。
     */
    public static AuthUser get() {
        return HOLDER.get();
    }

    /**
     * 当前登录用户；未登录时抛出 {@link BizException}（20001 UNAUTHENTICATED）。
     */
    public static AuthUser require() {
        AuthUser user = HOLDER.get();
        if (user == null) {
            throw new BizException(CommonErrorCode.UNAUTHENTICATED);
        }
        return user;
    }

    /**
     * 当前登录用户 id；未登录时抛出 20001。
     */
    public static long requireUid() {
        return require().uid();
    }

    public static void set(AuthUser user) {
        HOLDER.set(user);
    }

    public static void clear() {
        HOLDER.remove();
    }
}
