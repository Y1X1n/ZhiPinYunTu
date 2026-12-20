package com.zhipinyuntu.common.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记服务间内部接口（可标注在 Controller 方法或类上，M1_CONTRACTS §0 / DEV_STANDARDS §4.6）。
 *
 * <p>{@link AuthInterceptor} 遇到本注解时要求请求头 {@code X-Internal-Token} 等于
 * {@code ${INTERNAL_TOKEN:zpy-internal-dev-token}} 才放行（不要求 JWT）；不匹配返回 20003。
 * 此类接口不经网关对外暴露，仅内网 / 本地直连服务端口调用。</p>
 *
 * @author zhipinyuntu
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface InternalApi {
}
