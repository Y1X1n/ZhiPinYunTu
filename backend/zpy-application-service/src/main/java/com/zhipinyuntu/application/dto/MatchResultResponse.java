package com.zhipinyuntu.application.dto;

/**
 * 匹配评估结果回写响应（M1_CONTRACTS §6 内部接口 match-result：{@code {id,status,matchScore,matchStatus}}）。
 *
 * @author zhipinyuntu
 */
public record MatchResultResponse(long id, String status, Integer matchScore, String matchStatus) {
}
