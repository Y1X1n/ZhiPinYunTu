package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 内部接口回写面试题请求（M2_CONTRACTS §1.2 PUT /api/application/internal/interview-invites/{id}/questions）：
 * body {@code {questions:[{index, text, dimension, difficulty?}]}}（原样保存 hub-service 回写的题集）。
 *
 * @param questions 题集 JSON 数组（非空，否则 10002）
 * @author zhipinyuntu
 */
public record QuestionsPutRequest(JsonNode questions) {
}
