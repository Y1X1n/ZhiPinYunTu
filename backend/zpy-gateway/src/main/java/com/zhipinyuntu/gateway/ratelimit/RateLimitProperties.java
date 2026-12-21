package com.zhipinyuntu.gateway.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 网关限流配置（M8-5 NFR-04，前缀 {@code zpy.gateway.rate-limit}）。
 *
 * <ul>
 *   <li>{@code enabled}：限流总开关，默认开启；关闭时 {@link RedisRateLimitCounter} 不注册、{@code RateLimitFilter} 直接放行；</li>
 *   <li>{@code defaultLimit} / {@code defaultWindowSeconds}：普通 {@code /api/**} 请求固定窗口限额（默认 3000 次 / 60 秒，为本机 E2E 留量）；</li>
 *   <li>{@code authLimit} / {@code authWindowSeconds}：认证敏感路径（登录/注册/验证码/找回密码）固定窗口限额（默认 30 次 / 60 秒）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@ConfigurationProperties(prefix = "zpy.gateway.rate-limit")
public class RateLimitProperties {

    /** 是否开启网关限流。 */
    private boolean enabled = true;
    /** 普通路径固定窗口内允许的最大请求数。 */
    private long defaultLimit = 3000L;
    /** 普通路径固定窗口长度（秒）。 */
    private long defaultWindowSeconds = 60L;
    /** 认证敏感路径固定窗口内允许的最大请求数。 */
    private long authLimit = 30L;
    /** 认证敏感路径固定窗口长度（秒）。 */
    private long authWindowSeconds = 60L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getDefaultLimit() {
        return defaultLimit;
    }

    public void setDefaultLimit(long defaultLimit) {
        this.defaultLimit = defaultLimit;
    }

    public long getDefaultWindowSeconds() {
        return defaultWindowSeconds;
    }

    public void setDefaultWindowSeconds(long defaultWindowSeconds) {
        this.defaultWindowSeconds = defaultWindowSeconds;
    }

    public long getAuthLimit() {
        return authLimit;
    }

    public void setAuthLimit(long authLimit) {
        this.authLimit = authLimit;
    }

    public long getAuthWindowSeconds() {
        return authWindowSeconds;
    }

    public void setAuthWindowSeconds(long authWindowSeconds) {
        this.authWindowSeconds = authWindowSeconds;
    }
}
