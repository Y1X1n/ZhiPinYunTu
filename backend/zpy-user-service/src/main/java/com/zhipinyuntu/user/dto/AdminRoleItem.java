package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.AdminRole;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 管理员角色列表 / 新建 / 编辑响应条目（M7_CONTRACTS §1.2）。
 *
 * @param id         角色 id
 * @param code       角色编码
 * @param name       角色名称
 * @param description 角色描述（可空）
 * @param permissions 权限点列表
 * @param builtin    是否内置角色
 * @param userCount  引用该角色的管理员数量
 * @param createdAt  创建时间（ISO-8601 带时区）
 * @param updatedAt  更新时间（ISO-8601 带时区）
 * @author zhipinyuntu
 */
public record AdminRoleItem(
        long id,
        String code,
        String name,
        String description,
        List<String> permissions,
        boolean builtin,
        long userCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {

    public static AdminRoleItem from(AdminRole role, long userCount) {
        return new AdminRoleItem(
                role.id(),
                role.code(),
                role.name(),
                role.description(),
                role.permissions(),
                role.builtin(),
                userCount,
                toOffset(role.createdAt()),
                toOffset(role.updatedAt()));
    }

    private static OffsetDateTime toOffset(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }
}
