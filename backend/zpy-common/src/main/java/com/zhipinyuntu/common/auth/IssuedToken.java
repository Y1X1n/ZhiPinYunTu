package com.zhipinyuntu.common.auth;

import java.time.Instant;

/**
 * JWT 签发结果：Token 字符串与过期时间（UTC {@link Instant}）。
 *
 * @param token     已签名的 JWT（HS256）
 * @param expiresAt 过期时间
 * @author zhipinyuntu
 */
public record IssuedToken(String token, Instant expiresAt) {
}
