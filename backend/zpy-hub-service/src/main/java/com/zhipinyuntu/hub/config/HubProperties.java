package com.zhipinyuntu.hub.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 中枢下游配置（前缀 {@code zpy}，M1_CONTRACTS §7）。
 *
 * @author zhipinyuntu
 */
@ConfigurationProperties(prefix = "zpy")
public class HubProperties {

    /** application-service 地址（内部接口 match-status / match-result）。 */
    private String applicationServiceUrl = "http://127.0.0.1:8105";

    /** AI 服务地址（匹配评估 POST /api/ai/matching/evaluate）。 */
    private String aiServiceUrl = "http://127.0.0.1:8200";

    /** 内部接口 Token（X-Internal-Token）。 */
    private String internalToken = "zpy-internal-dev-token";

    public String getApplicationServiceUrl() {
        return applicationServiceUrl;
    }

    public void setApplicationServiceUrl(String applicationServiceUrl) {
        this.applicationServiceUrl = applicationServiceUrl;
    }

    public String getAiServiceUrl() {
        return aiServiceUrl;
    }

    public void setAiServiceUrl(String aiServiceUrl) {
        this.aiServiceUrl = aiServiceUrl;
    }

    public String getInternalToken() {
        return internalToken;
    }

    public void setInternalToken(String internalToken) {
        this.internalToken = internalToken;
    }
}
