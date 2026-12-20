package com.zhipinyuntu.hub;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 智能调度中枢启动类（端口 8109；PRD §4.3/§6.6：消费业务事件、派发 AI 任务、校验状态机后回传结果）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class HubServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(HubServiceApplication.class, args);
    }
}
