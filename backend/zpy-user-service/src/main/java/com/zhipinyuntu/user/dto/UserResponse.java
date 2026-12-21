package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.User;

/**
 * 用户信息响应（不含 passwordHash）。
 *
 * @author zhipinyuntu
 */
public record UserResponse(
        long id,
        String phone,
        String nickname,
        String avatarUrl,
        String role,
        String status,
        String email
) {

    public static UserResponse from(User user) {
        return new UserResponse(
                user.id(),
                user.phone(),
                user.nickname(),
                user.avatarUrl(),
                user.role(),
                user.status(),
                user.email());
    }
}
