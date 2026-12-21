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

    /**
     * 已注销账号手机号已匿名化为 {@code del_{id}_{epochMillis}}（且 deactivatedAt 非空）：
     * 返回 {@code phone=null}，避免 notify-service 向匿名占位号发送短信；其他用户字段原样返回。
     */
    public static InternalUserContactResponse from(User user) {
        String phone = user.phone();
        if (phone != null && (phone.startsWith("del_") || user.deactivatedAt() != null)) {
            phone = null;
        }
        return new InternalUserContactResponse(
                user.id(),
                phone,
                user.email(),
                user.nickname(),
                user.status());
    }
}
