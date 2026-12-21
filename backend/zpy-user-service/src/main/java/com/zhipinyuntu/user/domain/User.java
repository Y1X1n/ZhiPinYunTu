package com.zhipinyuntu.user.domain;

import java.time.Instant;

/**
 * 用户持久化实体，对应表 {@code user_svc.users}（仅用于 service/repository 内部，不直接对外返回）。
 *
 * <p>{@code adminRoleId} 仅对 {@code role = ADMIN} 有意义（M7 ADM-USR-03），普通用户为 null。</p>
 * <p>M8：{@code email}（小写存储，唯一）与 {@code deactivatedAt}（账号注销时间，未注销为 null）。</p>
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
        Long adminRoleId,
        String email,
        Instant deactivatedAt,
        Instant createdAt,
        Instant updatedAt
) {
}
