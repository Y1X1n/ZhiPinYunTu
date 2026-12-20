package com.zhipinyuntu.resume;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 简历服务启动类（端口 8104；PRD §4.3：简历解析 · 简历管理）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class ResumeServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(ResumeServiceApplication.class, args);
    }
}
