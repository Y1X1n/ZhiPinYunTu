package com.zhipinyuntu.common.autoconfigure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.auth.JwtProperties;
import com.zhipinyuntu.common.auth.JwtService;
import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.common.error.GlobalExceptionHandler;
import com.zhipinyuntu.common.trace.TraceIdFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * zpy-common 自动装配（通过 {@code META-INF/spring/...AutoConfiguration.imports} 注册）。
 *
 * <p>仅对 Servlet Web 应用（各业务微服务）生效：装配 {@link GlobalExceptionHandler}、
 * {@link TraceIdFilter} 以及 JWT 认证基础设施（{@link JwtService}、{@link PasswordHasher}、
 * {@link AuthInterceptor} 与拦截器注册）；WebFlux 应用（zpy-gateway）不满足条件，
 * 不会加载任何 webmvc / servlet 相关类（网关在自身配置中复用纯 Java 的 {@link JwtService}）。</p>
 *
 * <p>各业务服务无需把 {@code com.zhipinyuntu.common} 加入组件扫描。</p>
 *
 * @author zhipinyuntu
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = {"org.springframework.web.servlet.DispatcherServlet", "io.jsonwebtoken.Jwts"})
@EnableConfigurationProperties(JwtProperties.class)
public class ZpyCommonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceIdFilter traceIdFilter() {
        return new TraceIdFilter();
    }

    /**
     * JWT 服务：绑定 {@code zpy.jwt.secret} / {@code zpy.jwt.expire-hours}（见 {@link JwtProperties}）。
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtService jwtService(JwtProperties properties) {
        return new JwtService(properties.getSecret(), properties.getExpireHours());
    }

    /**
     * BCrypt 密码哈希工具。
     */
    @Bean
    @ConditionalOnMissingBean
    public PasswordHasher passwordHasher() {
        return new PasswordHasher();
    }

    /**
     * 登录态校验拦截器：校验 @InternalApi（X-Internal-Token），放行 @PublicApi，其余 /api/** 校验 Bearer Token。
     *
     * <p>内部接口 Token 取值优先级：{@code zpy.internal-token} 配置项 → 环境变量 {@code INTERNAL_TOKEN}
     * → 默认 {@code zpy-internal-dev-token}。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public AuthInterceptor authInterceptor(JwtService jwtService, ObjectMapper objectMapper,
                                           @Value("${zpy.internal-token:${INTERNAL_TOKEN:zpy-internal-dev-token}}")
                                           String internalToken) {
        return new AuthInterceptor(jwtService, objectMapper, internalToken);
    }

    /**
     * 注册认证拦截器：拦截 /api/**；排除 /api/*&#47;health、/actuator/**、/error（不拦截 actuator）。
     */
    @Bean
    public WebMvcConfigurer authWebMvcConfigurer(AuthInterceptor authInterceptor) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(authInterceptor)
                        .addPathPatterns("/api/**")
                        .excludePathPatterns("/api/*/health", "/actuator/**", "/error");
            }
        };
    }
}
