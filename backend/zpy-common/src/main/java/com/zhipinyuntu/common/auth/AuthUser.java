package com.zhipinyuntu.common.auth;

import java.util.List;

/**
 * 已认证用户信息（JWT 解析结果 / 请求上下文），对应 Token 中的 {@code uid}、{@code role} 与可选 {@code perms}。
 *
 * <p>{@code permissions} 语义（M7_CONTRACTS §0.3）：</p>
 * <ul>
 *   <li>{@code null}：Token 未携带 {@code perms} claim（旧 Token / 单测构造），视为不受限（仅对 ADMIN 生效，调用方先校验 role）；</li>
 *   <li>含 {@code *}：全部权限；</li>
 *   <li>否则为管理员角色被授予的权限点列表（如 {@code dashboard:view}）。</li>
 * </ul>
 *
 * @param uid         用户 id
 * @param role        角色（SEEKER / HR / ADMIN）
 * @param permissions 管理员权限点列表（SEEKER / HR 及旧 Token 为 null）
 * @author zhipinyuntu
 */
public record AuthUser(long uid, String role, List<String> permissions) {

    /** 兼容构造：不带权限声明（permissions = null，视为不受限）。 */
    public AuthUser(long uid, String role) {
        this(uid, role, null);
    }

    public AuthUser {
        if (permissions != null) {
            permissions = List.copyOf(permissions);
        }
    }

    /**
     * 是否拥有指定权限点：{@code permissions == null} 视为不受限；含 {@code *} 视为全部权限。
     */
    public boolean hasPermission(String permission) {
        if (permission == null || permission.isBlank()) {
            return false;
        }
        if (permissions == null) {
            return true;
        }
        return permissions.contains("*") || permissions.contains(permission);
    }
}
