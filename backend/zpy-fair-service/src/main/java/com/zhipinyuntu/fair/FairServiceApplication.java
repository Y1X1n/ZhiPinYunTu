package com.zhipinyuntu.fair;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 招聘会服务启动类（端口 8106；PRD §4.3：校园/社会招聘会）。
 *
 * @author zhipinyuntu
 */
@SpringBootApplication
public class FairServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(FairServiceApplication.class, args);
    }
}
