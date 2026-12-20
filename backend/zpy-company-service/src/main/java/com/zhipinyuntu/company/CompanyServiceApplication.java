package com.zhipinyuntu.company;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 企业服务启动类（端口 8102；PRD §4.3：企业认证 · 入驻审核）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class CompanyServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(CompanyServiceApplication.class, args);
    }
}
