package com.zhipinyuntu.job.dto;

/**
 * 渠道测试推送结果（M8_CONTRACTS §5.2）：{@code {status, httpStatus, error}}。
 *
 * @param status     SUCCESS / FAILED
 * @param httpStatus 下游 HTTP 状态码（连接异常时为空）
 * @param error      失败原因（成功为空，≤300 字符）
 * @author zhipinyuntu
 */
public record ChannelTestResult(String status, Integer httpStatus, String error) {
}
