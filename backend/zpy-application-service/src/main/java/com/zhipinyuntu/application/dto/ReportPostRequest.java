package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 内部接口回写面试评估报告请求（M2_CONTRACTS §1.2 POST /api/application/internal/interview-invites/{id}/report）：
 * body {@code {report: {...}, itemScores:[...]}}。
 *
 * @param report     AI-INT-04 评估报告（JSON 对象，非空，否则 10002）
 * @param itemScores 逐题评分数组（[{index, dimension, score, comment, coveredPoints}]，缺省按空数组处理）
 * @author zhipinyuntu
 */
public record ReportPostRequest(JsonNode report, JsonNode itemScores) {
}
