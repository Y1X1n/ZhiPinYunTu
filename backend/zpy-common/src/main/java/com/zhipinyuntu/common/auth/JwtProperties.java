package com.zhipinyuntu.common.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT 配置（前缀 {@code zpy.jwt}），由各服务 {@code application.yml} 通过环境变量注入：
 * {@code zpy.jwt.secret: ${JWT_SECRET:...}}、{@code zpy.jwt.expire-hours: ${JWT_EXPIRE_HOURS:168}}。
 *
 * <p>默认 secret 仅供本地开发使用（不少于 32 字节，满足 HS256 要求），生产环境必须通过环境变量覆盖。</p>
 *
 * @author zhipinyuntu
 */
@ConfigurationProperties(prefix = "zpy.jwt")
public class JwtProperties {

    /** 本地开发默认密钥（39 字节）；生产必须用 JWT_SECRET 覆盖。 */
    public static final String DEFAULT_SECRET = "zpy-dev-jwt-secret-change-me-0123456789";

    /** 默认过期小时数（7 天）。 */
    public static final long DEFAULT_EXPIRE_HOURS = 168L;

    /** HS256 签名密钥（不少于 32 字节）。 */
    private String secret = DEFAULT_SECRET;

    /** Token 有效期（小时）。 */
    private long expireHours = DEFAULT_EXPIRE_HOURS;

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public long getExpireHours() {
        return expireHours;
    }

    public void setExpireHours(long expireHours) {
        this.expireHours = expireHours;
    }
}
