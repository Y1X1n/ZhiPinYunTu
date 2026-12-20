package com.zhipinyuntu.user.dto;

import java.time.OffsetDateTime;

/**
 * 注册 / 登录成功响应：JWT + 过期时间（ISO-8601 带时区）+ 用户信息。
 *
 * @param token     JWT（后续请求放入 {@code Authorization: Bearer <token>}）
 * @param expiresAt 过期时间（ISO-8601 带时区）
 * @param user      用户信息（不含密码哈希）
 * @author zhipinyuntu
 */
public record AuthResponse(
        String token,
        OffsetDateTime expiresAt,
        UserResponse user
) {
}
