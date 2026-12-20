package com.zhipinyuntu.analytics;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 数据服务启动类（端口 8108；PRD §4.3：数据统计 · 报表分析）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class AnalyticsServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AnalyticsServiceApplication.class, args);
    }
}
