package com.zhipinyuntu.common.autoconfigure;

import com.zhipinyuntu.common.error.GlobalExceptionHandler;
import com.zhipinyuntu.common.trace.TraceIdFilter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

/**
 * zpy-common 自动装配（通过 {@code META-INF/spring/...AutoConfiguration.imports} 注册）。
 *
 * <p>仅对 Servlet Web 应用（各业务微服务）生效：装配 {@link GlobalExceptionHandler} 与
 * {@link TraceIdFilter}；WebFlux 应用（zpy-gateway）不满足条件，不会加载任何 webmvc 相关类。</p>
 *
 * <p>各业务服务无需把 {@code com.zhipinyuntu.common} 加入组件扫描。</p>
 *
 * @author zhipinyuntu
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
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
}
