package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.AdminRole;
import com.zhipinyuntu.user.domain.User;

import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 管理员账号条目（M7_CONTRACTS §1.2 管理员列表 / 创建 / 状态 / 角色变更响应）。
 *
 * <p>只暴露展示字段，<b>绝不包含 passwordHash</b>。</p>
 *
 * @param id        管理员用户 id
 * @param phone     手机号
 * @param nickname  昵称
 * @param status    账号状态（ACTIVE / DISABLED）
 * @param roleId    管理员角色 id（可空）
 * @param roleCode  角色编码（可空）
 * @param roleName  角色名称（可空）
 * @param builtin   是否内置角色
 * @param createdAt 创建时间（ISO-8601 带时区）
 * @author zhipinyuntu
 */
public record AdminAccountItem(
        long id,
        String phone,
        String nickname,
        String status,
        Long roleId,
        String roleCode,
        String roleName,
        boolean builtin,
        OffsetDateTime createdAt
) {

    public static AdminAccountItem from(User user, AdminRole role) {
        OffsetDateTime createdAt = user.createdAt() == null
                ? null
                : OffsetDateTime.ofInstant(user.createdAt(), ZoneId.systemDefault());
        return new AdminAccountItem(
                user.id(),
                user.phone(),
                user.nickname(),
                user.status(),
                role == null ? user.adminRoleId() : role.id(),
                role == null ? null : role.code(),
                role == null ? null : role.name(),
                role != null && role.builtin(),
                createdAt);
    }
}
