package com.zhipinyuntu.job.dto;

/**
 * 分发渠道新建 / 编辑请求体（M8_CONTRACTS §5.2）。
 *
 * <p>新建：{@code name / webhookUrl / secret} 必填，{@code enabled} 缺省 true；
 * 编辑：全部字段可选，{@code secret} 缺省或空串表示不修改。</p>
 *
 * @param name       渠道名称（1-50）
 * @param webhookUrl Webhook 地址（≤300，http:// 或 https:// 开头）
 * @param secret     签名密钥（8-64）
 * @param enabled    是否启用
 * @author zhipinyuntu
 */
public record ChannelUpsertRequest(String name, String webhookUrl, String secret, Boolean enabled) {
}
