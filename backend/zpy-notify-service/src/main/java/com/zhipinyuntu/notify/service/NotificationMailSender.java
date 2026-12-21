package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.notify.config.NotificationProperties;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Properties;

/**
 * 邮件通知发送器（NTF-03，M8_CONTRACTS §3.3）。
 *
 * <p>{@code zpy.notify.mail.host} 非空即启用；{@link JavaMailSenderImpl} 按配置动态构造
 * （auth / starttls / ssl 由配置决定，不使用 Spring Boot 的 {@code spring.mail.*} 自动配置）。
 * 发送失败抛出异常，由调用方 {@link NotificationChannelDispatcher} 捕获并记日志。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class NotificationMailSender {

    private final NotificationProperties properties;
    private final JavaMailSender mailSender;

    @Autowired
    public NotificationMailSender(NotificationProperties properties) {
        this.properties = properties;
        this.mailSender = isConfigured() ? buildMailSender(properties.getMail()) : null;
    }

    /**
     * 单测用：注入 mock {@link JavaMailSender}（不真正建连 SMTP）。
     */
    NotificationMailSender(NotificationProperties properties, JavaMailSender mailSender) {
        this.properties = properties;
        this.mailSender = mailSender;
    }

    /**
     * 邮件通道是否已配置（host 非空）。
     */
    public boolean isConfigured() {
        String host = properties.getMail().getHost();
        return host != null && !host.isBlank();
    }

    /**
     * 该分类是否在排除列表（{@code zpy.notify.mail.exclude-categories}，默认 MESSAGE，忽略大小写）。
     */
    public boolean isExcluded(NotificationCategory category) {
        if (category == null) {
            return false;
        }
        List<String> excluded = properties.getMail().getExcludeCategories();
        if (excluded == null) {
            return false;
        }
        for (String item : excluded) {
            if (item != null && item.trim().equalsIgnoreCase(category.name())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 发送纯文本邮件（UTF-8）。
     *
     * @throws IllegalStateException 未配置时调用
     */
    public void send(String to, String subject, String text) {
        if (!isConfigured()) {
            throw new IllegalStateException("邮件通道未配置");
        }
        JavaMailSender sender = mailSender;
        if (sender == null) {
            throw new IllegalStateException("邮件通道未初始化");
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.getMail().getFrom());
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        sender.send(message);
    }

    /**
     * 按配置动态构造 {@link JavaMailSenderImpl}（host / port / 凭据 / auth / starttls / ssl / 超时）。
     */
    JavaMailSenderImpl buildMailSender(NotificationProperties.Mail mail) {
        JavaMailSenderImpl impl = new JavaMailSenderImpl();
        impl.setHost(mail.getHost().trim());
        impl.setPort(mail.getPort());
        impl.setDefaultEncoding("UTF-8");
        if (mail.getUsername() != null && !mail.getUsername().isBlank()) {
            impl.setUsername(mail.getUsername());
        }
        if (mail.getPassword() != null && !mail.getPassword().isBlank()) {
            impl.setPassword(mail.getPassword());
        }
        Properties props = impl.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", String.valueOf(mail.isAuth()));
        props.put("mail.smtp.starttls.enable", String.valueOf(mail.isStarttls()));
        props.put("mail.smtp.ssl.enable", String.valueOf(mail.isSsl()));
        props.put("mail.smtp.connectiontimeout", "5000");
        props.put("mail.smtp.timeout", "5000");
        props.put("mail.smtp.writetimeout", "5000");
        return impl;
    }
}
