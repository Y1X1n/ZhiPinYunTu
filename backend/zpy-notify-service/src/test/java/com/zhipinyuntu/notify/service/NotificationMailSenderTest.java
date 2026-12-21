package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.notify.config.NotificationProperties;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;

/**
 * NotificationMailSender 单测：host 为空未配置、默认排除 MESSAGE、SimpleMailMessage 主题/正文/发件人、
 * JavaMailSenderImpl 动态构造属性（auth / starttls / ssl / port）。
 */
@ExtendWith(MockitoExtension.class)
class NotificationMailSenderTest {

    @Mock
    private JavaMailSender javaMailSender;

    private static NotificationProperties properties(String host) {
        NotificationProperties properties = new NotificationProperties();
        properties.getMail().setHost(host);
        return properties;
    }

    @Test
    void defaults_matchContract() {
        NotificationProperties properties = new NotificationProperties();
        assertThat(properties.getMail().getHost()).isEmpty();
        assertThat(properties.getMail().getPort()).isEqualTo(1025);
        assertThat(properties.getMail().getFrom()).isEqualTo("noreply@zhipinyuntu.local");
        assertThat(properties.getMail().isAuth()).isFalse();
        assertThat(properties.getMail().isStarttls()).isFalse();
        assertThat(properties.getMail().isSsl()).isFalse();
        assertThat(properties.getMail().getExcludeCategories()).containsExactly("MESSAGE");
        assertThat(properties.getSms().isEnabled()).isFalse();
        assertThat(properties.getSms().getWebhookUrl()).isEmpty();
        assertThat(properties.getSms().getWebhookToken()).isEmpty();
    }

    @Test
    void notConfigured_whenHostBlank() {
        NotificationMailSender sender = new NotificationMailSender(properties(""));
        assertThat(sender.isConfigured()).isFalse();
        assertThat(sender.isConfigured()).isFalse();

        NotificationProperties blank = properties("   ");
        assertThat(new NotificationMailSender(blank).isConfigured()).isFalse();
    }

    @Test
    void send_whenNotConfigured_throws() {
        NotificationMailSender sender = new NotificationMailSender(properties(""), javaMailSender);

        assertThatThrownBy(() -> sender.send("a@b.com", "subject", "text"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void excludedCategories_defaultMessageOnly() {
        NotificationMailSender sender = new NotificationMailSender(properties("127.0.0.1"));

        assertThat(sender.isConfigured()).isTrue();
        assertThat(sender.isExcluded(NotificationCategory.MESSAGE)).isTrue();
        assertThat(sender.isExcluded(NotificationCategory.APPLICATION)).isFalse();
        assertThat(sender.isExcluded(NotificationCategory.OFFER)).isFalse();
        assertThat(sender.isExcluded(NotificationCategory.COMPANY)).isFalse();
        assertThat(sender.isExcluded(NotificationCategory.SYSTEM)).isFalse();
        assertThat(sender.isExcluded(null)).isFalse();
    }

    @Test
    void excludedCategories_customListCaseInsensitive() {
        NotificationProperties props = properties("127.0.0.1");
        props.getMail().setExcludeCategories(List.of(" message ", "offer"));
        NotificationMailSender sender = new NotificationMailSender(props);

        assertThat(sender.isExcluded(NotificationCategory.MESSAGE)).isTrue();
        assertThat(sender.isExcluded(NotificationCategory.OFFER)).isTrue();
        assertThat(sender.isExcluded(NotificationCategory.APPLICATION)).isFalse();
    }

    @Test
    void excludedCategories_emptyOrNull_noneExcluded() {
        NotificationProperties props = properties("127.0.0.1");
        props.getMail().setExcludeCategories(List.of());
        assertThat(new NotificationMailSender(props).isExcluded(NotificationCategory.MESSAGE)).isFalse();

        props.getMail().setExcludeCategories(null);
        assertThat(new NotificationMailSender(props).isExcluded(NotificationCategory.MESSAGE)).isFalse();
    }

    @Test
    void send_buildsSimpleMailMessageAndDelegatesToMailSender() {
        NotificationProperties props = properties("smtp.example.com");
        props.getMail().setFrom("notify@example.com");
        NotificationMailSender sender = new NotificationMailSender(props, javaMailSender);

        sender.send("seeker@example.com", "[智聘云图] 标题", "正文");

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(javaMailSender).send(captor.capture());
        SimpleMailMessage message = captor.getValue();
        assertThat(message.getFrom()).isEqualTo("notify@example.com");
        assertThat(message.getTo()).containsExactly("seeker@example.com");
        assertThat(message.getSubject()).isEqualTo("[智聘云图] 标题");
        assertThat(message.getText()).isEqualTo("正文");
    }

    @Test
    void send_mailSenderException_propagates() {
        NotificationProperties props = properties("smtp.example.com");
        NotificationMailSender sender = new NotificationMailSender(props, javaMailSender);
        org.mockito.Mockito.doThrow(new RuntimeException("smtp down"))
                .when(javaMailSender).send(org.mockito.ArgumentMatchers.any(SimpleMailMessage.class));

        assertThatThrownBy(() -> sender.send("seeker@example.com", "s", "t"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("smtp down");
    }

    @Test
    void buildMailSender_appliesAllConfiguredProperties() {
        NotificationProperties props = properties("smtp.example.com");
        props.getMail().setPort(2525);
        props.getMail().setUsername("mailer");
        props.getMail().setPassword("secret");
        props.getMail().setAuth(true);
        props.getMail().setStarttls(true);
        props.getMail().setSsl(true);
        NotificationMailSender sender = new NotificationMailSender(props);

        JavaMailSenderImpl impl = sender.buildMailSender(props.getMail());

        assertThat(impl.getHost()).isEqualTo("smtp.example.com");
        assertThat(impl.getPort()).isEqualTo(2525);
        assertThat(impl.getUsername()).isEqualTo("mailer");
        assertThat(impl.getPassword()).isEqualTo("secret");
        Properties mailProps = impl.getJavaMailProperties();
        assertThat(mailProps.getProperty("mail.smtp.auth")).isEqualTo("true");
        assertThat(mailProps.getProperty("mail.smtp.starttls.enable")).isEqualTo("true");
        assertThat(mailProps.getProperty("mail.smtp.ssl.enable")).isEqualTo("true");
        assertThat(mailProps.getProperty("mail.transport.protocol")).isEqualTo("smtp");
    }

    @Test
    void buildMailSender_defaultFlagsFalseAndBlankCredentialsOmitted() {
        NotificationProperties props = properties("smtp.example.com");
        NotificationMailSender sender = new NotificationMailSender(props);

        JavaMailSenderImpl impl = sender.buildMailSender(props.getMail());

        assertThat(impl.getPort()).isEqualTo(1025);
        assertThat(impl.getUsername()).isNull();
        assertThat(impl.getPassword()).isNull();
        Properties mailProps = impl.getJavaMailProperties();
        assertThat(mailProps.getProperty("mail.smtp.auth")).isEqualTo("false");
        assertThat(mailProps.getProperty("mail.smtp.starttls.enable")).isEqualTo("false");
        assertThat(mailProps.getProperty("mail.smtp.ssl.enable")).isEqualTo("false");
    }

    @Test
    void constructedWithHost_doesNotThrowOnCreation() {
        assertThatCode(() -> new NotificationMailSender(properties("127.0.0.1"))).doesNotThrowAnyException();
        assertThatCode(() -> new NotificationMailSender(properties(""))).doesNotThrowAnyException();
    }
}
