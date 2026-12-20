package com.zhipinyuntu.application;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 投递服务启动类（端口 8105；PRD §4.3：简历投递 · 进度跟踪）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class ApplicationServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApplicationServiceApplication.class, args);
    }
}
