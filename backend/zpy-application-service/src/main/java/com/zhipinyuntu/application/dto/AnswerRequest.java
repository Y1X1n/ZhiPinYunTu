package com.zhipinyuntu.application.dto;

/**
 * 提交作答请求（M2_CONTRACTS §1.3 POST /api/application/interviews/{inviteId}/answers）：
 * body {@code {questionIndex, text, isFollowup?: false}}。
 *
 * @param questionIndex 题号（须等于会话当前题号，否则 10002）
 * @param text          作答文本（去空白后 1–5000 字，否则 10002）
 * @param isFollowup    是否为追问作答（缺省 false）
 * @author zhipinyuntu
 */
public record AnswerRequest(Integer questionIndex, String text, Boolean isFollowup) {
}
