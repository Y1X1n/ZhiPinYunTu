package com.zhipinyuntu.application.dto;

/**
 * 发送消息请求（M2_CONTRACTS §1.1 POST /api/application/conversations/{id}/messages，body {@code {content}}）。
 *
 * @param content 消息内容（去首尾空白后 1–2000 字，否则 10002）
 * @author zhipinyuntu
 */
public record MessageSendRequest(String content) {
}
