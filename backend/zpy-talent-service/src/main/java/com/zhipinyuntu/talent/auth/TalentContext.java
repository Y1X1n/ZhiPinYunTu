package com.zhipinyuntu.talent.auth;

import java.util.List;
import java.util.Set;

/**
 * 当前请求在人才域内的权限与数据范围快照。
 *
 * <p>{@code orgIds} 与 {@code allCompanyScope} 仅针对本次调用守卫要求的权限点对应的授权行计算，
 * 防止多角色用户的「角色 A 权限 + 角色 B 部门范围」混淆越权。</p>
 */
public record TalentContext(
        long userId,
        long companyId,
        Set<String> roles,
        Set<String> permissions,
        boolean allCompanyScope,
        List<Long> orgIds,
        Long employeeId) {

    public TalentContext {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
        orgIds = orgIds == null ? List.of() : List.copyOf(orgIds);
    }

    public boolean hasPermission(String permission) {
        return permission != null && permissions.contains(permission);
    }

    public boolean canAccessOrg(Long orgId) {
        return allCompanyScope || (orgId != null && orgIds.contains(orgId));
    }

    public String dataScope() {
        return allCompanyScope ? "ALL_COMPANY" : "ORG_TREE";
    }
}
