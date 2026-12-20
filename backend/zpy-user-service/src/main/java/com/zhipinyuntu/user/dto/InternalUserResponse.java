package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.User;

/**
 * 内部按手机号查询用户响应（M5_CONTRACTS §1.1；不含 passwordHash）。
 *
 * @author zhipinyuntu
 */
public record InternalUserResponse(
        long id,
        String nickname,
        String phone,
        String role,
        String status) {

    public static InternalUserResponse from(User user) {
        return new InternalUserResponse(
                user.id(),
                user.nickname(),
                user.phone(),
                user.role(),
                user.status());
    }
}
