package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.User;

import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 管理端用户列表 / 状态变更响应条目（M3_CONTRACTS §4 ADM-USR-01）。
 *
 * <p>只暴露展示字段，<b>绝不包含 passwordHash</b>；{@code createdAt} 为 ISO-8601 带时区时间。</p>
 *
 * @author zhipinyuntu
 */
public record AdminUserItem(
        long id,
        String phone,
        String nickname,
        String avatarUrl,
        String role,
        String status,
        OffsetDateTime createdAt
) {

    public static AdminUserItem from(User user) {
        OffsetDateTime createdAt = user.createdAt() == null
                ? null
                : OffsetDateTime.ofInstant(user.createdAt(), ZoneId.systemDefault());
        return new AdminUserItem(
                user.id(),
                user.phone(),
                user.nickname(),
                user.avatarUrl(),
                user.role(),
                user.status(),
                createdAt);
    }
}
