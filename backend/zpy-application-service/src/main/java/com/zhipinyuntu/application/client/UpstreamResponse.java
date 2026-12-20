package com.zhipinyuntu.application.client;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 下游服务 HTTP 响应包装（统一解析 {@code Result} 信封：{@code {code, message, data, traceId}}）。
 *
 * @param status HTTP 状态码
 * @param body   响应 JSON（非 JSON / 空响应为 {@code null}）
 * @author zhipinyuntu
 */
public record UpstreamResponse(int status, JsonNode body) {

    public boolean is2xx() {
        return status >= 200 && status < 300;
    }

    /**
     * {@code Result.code}；响应体缺失或非 {@code Result} 信封时返回 -1。
     */
    public int code() {
        if (body != null && body.isObject() && body.has("code") && body.get("code").canConvertToInt()) {
            return body.get("code").asInt();
        }
        return -1;
    }

    public String message() {
        if (body != null && body.isObject() && body.hasNonNull("message")) {
            return body.get("message").asText();
        }
        return null;
    }

    /**
     * {@code Result.data}；缺失或为 null 返回 {@code null}。
     */
    public JsonNode data() {
        if (body == null || !body.isObject()) {
            return null;
        }
        JsonNode data = body.get("data");
        return data == null || data.isNull() ? null : data;
    }

    /**
     * 业务成功：HTTP 2xx 且 {@code code == 0}。
     */
    public boolean isSuccess() {
        return is2xx() && code() == 0;
    }
}
