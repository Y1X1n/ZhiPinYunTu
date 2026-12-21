package com.zhipinyuntu.user.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 邮件通道（M8 ACC-02 / ACC-06）：host 非空即已配置；发送时动态构造 {@link JavaMailSenderImpl}
 * （auth / starttls / ssl 由 {@code zpy.mail.*} 配置决定）；失败抛异常由调用方映射 21011。
 *
 * @author zhipinyuntu
 */
@Component
public class MailClient {

    /** 连接超时（毫秒）。 */
    static final String CONNECT_TIMEOUT_MS = "5000";
    /** 读超时（毫秒）。 */
    static final String READ_TIMEOUT_MS = "10000";
    /** 写超时（毫秒）。 */
    static final String WRITE_TIMEOUT_MS = "10000";

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String from;
    private final boolean auth;
    private final boolean starttls;
    private final boolean ssl;

    public MailClient(@Value("${zpy.mail.host:}") String host,
                      @Value("${zpy.mail.port:1025}") int port,
                      @Value("${zpy.mail.username:}") String username,
                      @Value("${zpy.mail.password:}") String password,
                      @Value("${zpy.mail.from:noreply@zhipinyuntu.local}") String from,
                      @Value("${zpy.mail.auth:false}") boolean auth,
                      @Value("${zpy.mail.starttls:false}") boolean starttls,
                      @Value("${zpy.mail.ssl:false}") boolean ssl) {
        this.host = host == null ? "" : host.trim();
        this.port = port;
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
        this.from = (from == null || from.isBlank()) ? "noreply@zhipinyuntu.local" : from.trim();
        this.auth = auth;
        this.starttls = starttls;
        this.ssl = ssl;
    }

    /**
     * 是否已配置：host 非空。
     */
    public boolean configured() {
        return !host.isEmpty();
    }

    /**
     * 发送纯文本邮件；未配置或发送失败抛出异常（由调用方映射 21008 / 21011）。
     */
    public void send(String to, String subject, String text) {
        if (!configured()) {
            throw new IllegalStateException("邮件服务未配置");
        }
        JavaMailSenderImpl sender = createSender();
        MimeMessage message = sender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(text, false);
        } catch (MessagingException ex) {
            throw new IllegalStateException("构造邮件失败", ex);
        }
        sender.send(message);
    }

    /**
     * 按当前配置构造 JavaMailSenderImpl（包内可见便于单测断言 auth / starttls / ssl 等属性）。
     */
    JavaMailSenderImpl createSender() {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        if (!username.isBlank()) {
            sender.setUsername(username);
        }
        if (!password.isBlank()) {
            sender.setPassword(password);
        }
        Properties props = sender.getJavaMailProperties();
        props.put("mail.smtp.auth", Boolean.toString(auth));
        props.put("mail.smtp.starttls.enable", Boolean.toString(starttls));
        props.put("mail.smtp.ssl.enable", Boolean.toString(ssl));
        props.put("mail.smtp.connectiontimeout", CONNECT_TIMEOUT_MS);
        props.put("mail.smtp.timeout", READ_TIMEOUT_MS);
        props.put("mail.smtp.writetimeout", WRITE_TIMEOUT_MS);
        return sender;
    }

    String from() {
        return from;
    }
}
