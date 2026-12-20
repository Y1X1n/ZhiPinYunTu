package com.zhipinyuntu.hub.client;

/**
 * 中枢调用下游（application-service / AI 服务）失败异常。
 *
 * @author zhipinyuntu
 */
public class UpstreamException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public UpstreamException(String message) {
        super(message);
    }

    public UpstreamException(String message, Throwable cause) {
        super(message, cause);
    }
}
