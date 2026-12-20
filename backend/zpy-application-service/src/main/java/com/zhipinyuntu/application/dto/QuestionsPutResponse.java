package com.zhipinyuntu.application.dto;

/**
 * 内部接口回写面试题响应（M2_CONTRACTS §1.2：{@code {id, questionsReady}}）。
 *
 * @author zhipinyuntu
 */
public record QuestionsPutResponse(long id, boolean questionsReady) {
}
