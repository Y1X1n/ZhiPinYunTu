package com.zhipinyuntu.user.domain;

import java.time.Instant;

/**
 * 用户持久化实体，对应表 {@code user_svc.users}（仅用于 service/repository 内部，不直接对外返回）。
 *
 * @author zhipinyuntu
 */
public record User(
        long id,
        String phone,
        String passwordHash,
        String nickname,
        String avatarUrl,
        String role,
        String status,
        Instant createdAt,
        Instant updatedAt
) {
}
