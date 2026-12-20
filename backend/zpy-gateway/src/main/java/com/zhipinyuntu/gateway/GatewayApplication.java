package com.zhipinyuntu.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * API 网关启动类（Spring Cloud Gateway · WebFlux，端口 8080）。
 *
 * <p>职责（DEV_STANDARDS §4.6）：所有外部流量统一入口；路由、JWT 校验、限流、熔断、CORS。
 * M0 仅搭建骨架与健康检查，路由规则见 {@code application.yml} 中的占位注释。</p>
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
