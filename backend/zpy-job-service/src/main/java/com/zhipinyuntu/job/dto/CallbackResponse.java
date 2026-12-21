package com.zhipinyuntu.job.dto;

/**
 * 渠道回传响应（M8_CONTRACTS §5.2）：{@code {received: true}}。
 *
 * @param received 是否已接收
 * @author zhipinyuntu
 */
public record CallbackResponse(boolean received) {
}
