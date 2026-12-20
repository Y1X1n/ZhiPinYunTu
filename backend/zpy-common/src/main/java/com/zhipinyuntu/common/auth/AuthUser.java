package com.zhipinyuntu.common.auth;

/**
 * 已认证用户信息（JWT 解析结果 / 请求上下文），对应 Token 中的 {@code uid} 与 {@code role}。
 *
 * @param uid  用户 id
 * @param role 角色（SEEKER / HR / ADMIN）
 * @author zhipinyuntu
 */
public record AuthUser(long uid, String role) {
}
