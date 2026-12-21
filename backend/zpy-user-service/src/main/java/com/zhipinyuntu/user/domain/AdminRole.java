package com.zhipinyuntu.user.domain;

import java.time.Instant;
import java.util.List;

/**
 * 管理员角色持久化实体，对应表 {@code user_svc.admin_roles}（M7 ADM-USR-03）。
 *
 * @param id          角色 id
 * @param code        角色编码（唯一；自定义角色匹配 {@code ^[A-Z][A-Z0-9_]{1,29}$}）
 * @param name        角色名称
 * @param description 角色描述（可空）
 * @param permissions 权限点列表（{@code ["*"]} 表示全部权限）
 * @param builtin     是否内置角色（不可删除）
 * @param createdAt   创建时间
 * @param updatedAt   更新时间
 * @author zhipinyuntu
 */
public record AdminRole(
        long id,
        String code,
        String name,
        String description,
        List<String> permissions,
        boolean builtin,
        Instant createdAt,
        Instant updatedAt
) {

    /** 内置超级管理员角色编码（不可修改 / 不可删除）。 */
    public static final String CODE_SUPER_ADMIN = "SUPER_ADMIN";
    /** 内置审核员角色编码。 */
    public static final String CODE_AUDITOR = "AUDITOR";
    /** 内置运营角色编码。 */
    public static final String CODE_OPERATOR = "OPERATOR";

    public AdminRole {
        permissions = permissions == null ? List.of() : List.copyOf(permissions);
    }

    /** 是否为内置超级管理员角色。 */
    public boolean isSuperAdmin() {
        return CODE_SUPER_ADMIN.equals(code);
    }
}
