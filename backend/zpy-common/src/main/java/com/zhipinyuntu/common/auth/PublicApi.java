package com.zhipinyuntu.common.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记免登录的公开接口（可标注在 Controller 方法或类上）。
 *
 * <p>{@link AuthInterceptor} 遇到本注解时跳过 Token 校验（如注册、登录）。</p>
 *
 * @author zhipinyuntu
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface PublicApi {
}
