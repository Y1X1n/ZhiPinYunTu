package com.zhipinyuntu.notify.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NotificationProperties 绑定单测：缺省值（不配置环境变量时通道关闭）、逗号分隔 exclude-categories、
 * sms 开关与 webhook 配置绑定。
 */
class NotificationPropertiesBindingTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(NotificationProperties.class)
    static class PropertiesConfig {
    }

    @Test
    void defaults_bindWithoutAnyProperty() {
        runner.run(context -> {
            NotificationProperties properties = context.getBean(NotificationProperties.class);
            assertThat(properties.getMail().getHost()).isEmpty();
            assertThat(properties.getMail().getPort()).isEqualTo(1025);
            assertThat(properties.getMail().getUsername()).isEmpty();
            assertThat(properties.getMail().getPassword()).isEmpty();
            assertThat(properties.getMail().getFrom()).isEqualTo("noreply@zhipinyuntu.local");
            assertThat(properties.getMail().isAuth()).isFalse();
            assertThat(properties.getMail().isStarttls()).isFalse();
            assertThat(properties.getMail().isSsl()).isFalse();
            assertThat(properties.getMail().getExcludeCategories()).containsExactly("MESSAGE");
            assertThat(properties.getSms().isEnabled()).isFalse();
            assertThat(properties.getSms().getWebhookUrl()).isEmpty();
            assertThat(properties.getSms().getWebhookToken()).isEmpty();
        });
    }

    @Test
    void explicitProperties_bindMailAndSms() {
        runner.withPropertyValues(
                        "zpy.notify.mail.host=127.0.0.1",
                        "zpy.notify.mail.port=1025",
                        "zpy.notify.mail.username=mailer",
                        "zpy.notify.mail.password=pw",
                        "zpy.notify.mail.from=custom@example.com",
                        "zpy.notify.mail.auth=true",
                        "zpy.notify.mail.starttls=true",
                        "zpy.notify.mail.ssl=false",
                        "zpy.notify.mail.exclude-categories=MESSAGE,OFFER",
                        "zpy.notify.sms.enabled=true",
                        "zpy.notify.sms.webhook-url=http://127.0.0.1:18081/sms",
                        "zpy.notify.sms.webhook-token=tok")
                .run(context -> {
                    NotificationProperties properties = context.getBean(NotificationProperties.class);
                    assertThat(properties.getMail().getHost()).isEqualTo("127.0.0.1");
                    assertThat(properties.getMail().getPort()).isEqualTo(1025);
                    assertThat(properties.getMail().getUsername()).isEqualTo("mailer");
                    assertThat(properties.getMail().getPassword()).isEqualTo("pw");
                    assertThat(properties.getMail().getFrom()).isEqualTo("custom@example.com");
                    assertThat(properties.getMail().isAuth()).isTrue();
                    assertThat(properties.getMail().isStarttls()).isTrue();
                    assertThat(properties.getMail().isSsl()).isFalse();
                    assertThat(properties.getMail().getExcludeCategories()).containsExactly("MESSAGE", "OFFER");
                    assertThat(properties.getSms().isEnabled()).isTrue();
                    assertThat(properties.getSms().getWebhookUrl()).isEqualTo("http://127.0.0.1:18081/sms");
                    assertThat(properties.getSms().getWebhookToken()).isEqualTo("tok");
                });
    }
}
