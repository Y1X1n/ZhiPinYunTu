package com.zhipinyuntu.job;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 职位服务启动类（端口 8103；PRD §4.3：职位发布 · 职位管理）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class JobServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(JobServiceApplication.class, args);
    }
}
