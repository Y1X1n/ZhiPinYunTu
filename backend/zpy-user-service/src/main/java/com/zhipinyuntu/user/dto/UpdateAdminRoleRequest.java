package com.zhipinyuntu.user.dto;

import java.util.List;

/**
 * 修改管理员角色请求（PUT /api/user/admin/roles/{id}，M7_CONTRACTS §1.2）：部分更新，null 表示不修改。
 *
 * @param name        角色名称（可选，1-50）
 * @param description 角色描述（可选，≤200；空串表示清空）
 * @param permissions 权限点列表（可选；提供时须非空、仅目录内、不含 {@code *}）
 * @author zhipinyuntu
 */
public record UpdateAdminRoleRequest(
        String name,
        String description,
        List<String> permissions
) {
}
