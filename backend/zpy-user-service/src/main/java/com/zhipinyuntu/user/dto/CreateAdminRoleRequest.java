package com.zhipinyuntu.user.dto;

import java.util.List;

/**
 * 新建管理员角色请求（POST /api/user/admin/roles，M7_CONTRACTS §1.2）。
 *
 * @param code        角色编码（必填，匹配 {@code ^[A-Z][A-Z0-9_]{1,29}$}）
 * @param name        角色名称（必填，1-50）
 * @param description 角色描述（可选，≤200）
 * @param permissions 权限点列表（非空，仅目录内 10 个 code，不允许 {@code *}）
 * @author zhipinyuntu
 */
public record CreateAdminRoleRequest(
        String code,
        String name,
        String description,
        List<String> permissions
) {
}
