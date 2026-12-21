package com.zhipinyuntu.user.dto;

import com.zhipinyuntu.user.domain.User;

/**
 * 内部用户联系方式响应（M8）：{@code {id, phone, email, nickname, status}}（不含 passwordHash）。
 *
 * <p>供 notify-service 发送邮件/短信通知时查询用户联系方式。</p>
 *
 * @author zhipinyuntu
 */
public record InternalUserContactResponse(
        long id,
        String phone,
        String email,
        String nickname,
        String status) {

    public static InternalUserContactResponse from(User user) {
        return new InternalUserContactResponse(
                user.id(),
                user.phone(),
                user.email(),
                user.nickname(),
                user.status());
    }
}
