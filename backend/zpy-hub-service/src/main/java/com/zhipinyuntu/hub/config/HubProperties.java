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

    /** talent-service 地址（国金人才域内部拉输入与结果回写接口）。 */
    private String talentServiceUrl = "http://127.0.0.1:8110";

    /** AI 服务地址（匹配评估 POST /api/ai/matching/evaluate）。 */
    private String aiServiceUrl = "http://127.0.0.1:8200";

    /** 内部接口 Token（X-Internal-Token）。 */
    private String internalToken = "zpy-internal-dev-token";

    /** 全局 AI 调用并发上限（HUB_AI_MAX_CONCURRENCY，默认 3；M8_CONTRACTS §8）。 */
    private int aiMaxConcurrency = 3;

    /** 批量匹配（MATCH_EVALUATE，低优先级）AI 并发上限（HUB_BATCH_MAX_CONCURRENCY，默认 1）。 */
    private int batchMaxConcurrency = 1;

    /** 获取 AI 并发配额的最长等待毫秒数（HUB_AI_ACQUIRE_TIMEOUT_MS，默认 120000）。 */
    private long aiAcquireTimeoutMs = 120_000L;

    public String getApplicationServiceUrl() {
        return applicationServiceUrl;
    }

    public void setApplicationServiceUrl(String applicationServiceUrl) {
        this.applicationServiceUrl = applicationServiceUrl;
    }

    public String getTalentServiceUrl() {
        return talentServiceUrl;
    }

    public void setTalentServiceUrl(String talentServiceUrl) {
        this.talentServiceUrl = talentServiceUrl;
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

    public int getAiMaxConcurrency() {
        return aiMaxConcurrency;
    }

    public void setAiMaxConcurrency(int aiMaxConcurrency) {
        this.aiMaxConcurrency = aiMaxConcurrency;
    }

    public int getBatchMaxConcurrency() {
        return batchMaxConcurrency;
    }

    public void setBatchMaxConcurrency(int batchMaxConcurrency) {
        this.batchMaxConcurrency = batchMaxConcurrency;
    }

    public long getAiAcquireTimeoutMs() {
        return aiAcquireTimeoutMs;
    }

    public void setAiAcquireTimeoutMs(long aiAcquireTimeoutMs) {
        this.aiAcquireTimeoutMs = aiAcquireTimeoutMs;
    }
}
