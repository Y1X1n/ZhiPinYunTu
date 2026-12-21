package com.zhipinyuntu.user.dto;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 当前管理员信息响应（GET /api/user/admin/me，M7_CONTRACTS §1.2）。
 *
 * <p>无角色兜底：{@code roleId/roleCode/roleName = null}、{@code builtin = false}、{@code permissions = ["*"]}。</p>
 *
 * @param id          管理员用户 id
 * @param phone       手机号
 * @param nickname    昵称
 * @param status      账号状态（ACTIVE / DISABLED）
 * @param roleId      管理员角色 id（无角色为 null）
 * @param roleCode    角色编码（无角色为 null）
 * @param roleName    角色名称（无角色为 null）
 * @param builtin     是否内置角色
 * @param permissions 权限点列表
 * @author zhipinyuntu
 */
public record AdminMeResponse(
        long id,
        String phone,
        String nickname,
        String status,
        Long roleId,
        String roleCode,
        String roleName,
        boolean builtin,
        List<String> permissions
) {
}
