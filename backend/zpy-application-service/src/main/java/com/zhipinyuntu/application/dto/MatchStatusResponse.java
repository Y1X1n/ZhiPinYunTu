package com.zhipinyuntu.application.dto;

/**
 * 匹配评估开始响应（M1_CONTRACTS §6 内部接口 match-status：{@code {id,status,matchStatus}}）。
 *
 * @author zhipinyuntu
 */
public record MatchStatusResponse(long id, String status, String matchStatus) {
}
