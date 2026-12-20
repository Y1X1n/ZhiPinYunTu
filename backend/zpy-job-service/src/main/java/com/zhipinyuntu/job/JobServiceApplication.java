package com.zhipinyuntu.job;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 职位服务启动类（端口 8103；PRD §4.3：职位发布 · 职位管理）。
 *
 * <p>M6_CONTRACTS §2：启用定时任务（职位到期自动过期，见 {@code JobExpireScheduler}）。</p>
 *
 * @author zhipinyuntu
 */
@EnableScheduling
@SpringBootApplication
public class JobServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(JobServiceApplication.class, args);
    }
}
