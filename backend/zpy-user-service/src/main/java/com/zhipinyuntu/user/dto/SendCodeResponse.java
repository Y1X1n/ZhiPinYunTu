package com.zhipinyuntu.user.dto;

/**
 * 发送验证码响应（M8）：{@code {channel, expiresInSeconds, cooldownSeconds}}。
 *
 * @param channel          发送渠道 EMAIL / SMS
 * @param expiresInSeconds 验证码有效期（秒，固定 600）
 * @param cooldownSeconds  重发冷却（秒，固定 60）
 * @author zhipinyuntu
 */
public record SendCodeResponse(String channel, int expiresInSeconds, int cooldownSeconds) {
}
