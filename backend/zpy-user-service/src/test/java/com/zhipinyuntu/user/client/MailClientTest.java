package com.zhipinyuntu.user.client;

import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * MailClient 单测（M8）：host 空=未配置；按 zpy.mail.* 动态构造 JavaMailSenderImpl
 * （auth / starttls / ssl 属性、超时、from）；未配置或发送失败抛出异常（调用方映射 21011）。
 */
class MailClientTest {

    private static MailClient client(String host, boolean auth, boolean starttls, boolean ssl) {
        return new MailClient(host, 2525, "mailer", "secret", "noreply@zhipinyuntu.local",
                auth, starttls, ssl);
    }

    @Test
    void configured_reflectsHostPresence() {
        assertThat(client("", false, false, false).configured()).isFalse();
        assertThat(client("   ", false, false, false).configured()).isFalse();
        assertThat(client("127.0.0.1", false, false, false).configured()).isTrue();
    }

    @Test
    void send_whenNotConfigured_throwsIllegalState() {
        MailClient mailClient = client("", false, false, false);

        assertThatThrownBy(() -> mailClient.send("to@example.com", "主题", "正文"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void createSender_appliesConfiguredProperties() {
        JavaMailSenderImpl sender = client("smtp.example.com", true, true, true).createSender();

        assertThat(sender.getHost()).isEqualTo("smtp.example.com");
        assertThat(sender.getPort()).isEqualTo(2525);
        assertThat(sender.getUsername()).isEqualTo("mailer");
        assertThat(sender.getPassword()).isEqualTo("secret");
        Properties props = sender.getJavaMailProperties();
        assertThat(props.get("mail.smtp.auth")).isEqualTo("true");
        assertThat(props.get("mail.smtp.starttls.enable")).isEqualTo("true");
        assertThat(props.get("mail.smtp.ssl.enable")).isEqualTo("true");
        assertThat(props.get("mail.smtp.connectiontimeout")).isEqualTo(MailClient.CONNECT_TIMEOUT_MS);
        assertThat(props.get("mail.smtp.timeout")).isEqualTo(MailClient.READ_TIMEOUT_MS);
        assertThat(props.get("mail.smtp.writetimeout")).isEqualTo(MailClient.WRITE_TIMEOUT_MS);
    }

    @Test
    void createSender_defaultsDisableAuthStarttlsSslAndBlankCredentialsIgnored() {
        MailClient mailClient = new MailClient("127.0.0.1", 1025, "", "", "", false, false, false);
        JavaMailSenderImpl sender = mailClient.createSender();

        assertThat(sender.getUsername()).isNull();
        assertThat(sender.getPassword()).isNull();
        assertThat(sender.getJavaMailProperties().get("mail.smtp.auth")).isEqualTo("false");
        assertThat(sender.getJavaMailProperties().get("mail.smtp.starttls.enable")).isEqualTo("false");
        assertThat(sender.getJavaMailProperties().get("mail.smtp.ssl.enable")).isEqualTo("false");
        assertThat(mailClient.from()).isEqualTo("noreply@zhipinyuntu.local");
    }

    @Test
    void send_unreachableSmtp_propagatesException() {
        // 本机 1 号端口不可达：连接失败应抛出异常由调用方映射 21011（不会吞掉）
        MailClient mailClient = new MailClient("127.0.0.1", 1, "", "", "noreply@zhipinyuntu.local",
                false, false, false);

        assertThatThrownBy(() -> mailClient.send("to@example.com", "主题", "正文"))
                .isInstanceOf(RuntimeException.class);
    }
}
