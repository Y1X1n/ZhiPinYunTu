package com.zhipinyuntu.application.dto;

/**
 * 匹配评估开始请求（M1_CONTRACTS §6 内部接口 match-status，body {@code {status:"RUNNING"}}）。
 *
 * @param status 目标匹配状态（仅支持 RUNNING）
 * @author zhipinyuntu
 */
public record MatchStatusRequest(String status) {
}
