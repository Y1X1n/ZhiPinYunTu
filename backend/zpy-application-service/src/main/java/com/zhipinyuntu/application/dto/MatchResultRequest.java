package com.zhipinyuntu.application.dto;

import java.util.Map;

/**
 * 匹配评估结果回写请求（M1_CONTRACTS §6 内部接口 match-result）。
 *
 * <p>成功：{@code {success:true, score, dimensions:{skill,experience,education,salary,city}, reason}}；
 * 失败：{@code {success:false, error}}。</p>
 *
 * @param success    是否成功（必填）
 * @param score      匹配总分（成功时必填，0-100 整数）
 * @param dimensions 五维度分（成功时写入）
 * @param reason     匹配理由（成功时写入）
 * @param error      失败原因（失败时记录日志）
 * @author zhipinyuntu
 */
public record MatchResultRequest(
        Boolean success,
        Integer score,
        Map<String, Object> dimensions,
        String reason,
        String error) {
}
