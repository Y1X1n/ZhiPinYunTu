package com.zhipinyuntu.notify;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 通知服务启动类（端口 8107；PRD §4.3：消息通知 · 邮件/短信）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class NotifyServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotifyServiceApplication.class, args);
    }
}
