package com.zhipinyuntu.hub.client;

/**
 * 国金人才域下游调用异常（Hub → talent-service 内部接口 / AI FastAPI）。
 *
 * <p>{@code retryable} 标识是否值得上层重试：网络异常、超时、HTTP 5xx / 408 / 429 为 {@code true}；
 * HTTP 403（Token 配错）、其余 4xx、Result {@code code!=0}、响应结构不合法等为 {@code false}。</p>
 *
 * @author zhipinyuntu
 */
public class TalentHubException extends UpstreamException {

    private static final long serialVersionUID = 1L;

    private final boolean retryable;
    private final Integer statusCode;

    public TalentHubException(String message, boolean retryable, Integer statusCode) {
        super(message);
        this.retryable = retryable;
        this.statusCode = statusCode;
    }

    public TalentHubException(String message, boolean retryable, Integer statusCode, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
        this.statusCode = statusCode;
    }

    public boolean isRetryable() {
        return retryable;
    }

    public Integer getStatusCode() {
        return statusCode;
    }
}
