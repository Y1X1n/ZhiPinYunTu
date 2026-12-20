package com.zhipinyuntu.job.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * AI 生成职位描述与画像响应（POST /api/job/jobs/{id}/generate，HR-JOB-02，M1_CONTRACTS §4）。
 *
 * @param description JD 正文
 * @param profile     岗位画像 {@code {skills[], dimensions[{name,weight,requirement}], summary}}
 */
public record GenerateResponse(String description, JsonNode profile) {
}
