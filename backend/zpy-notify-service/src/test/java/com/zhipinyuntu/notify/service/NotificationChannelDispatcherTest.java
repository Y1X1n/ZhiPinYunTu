package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.notify.client.UserContactClient;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * NotificationChannelDispatcher 单测：未配置跳过（不查联系方式）、分类排除、邮箱/手机号为空跳过、
 * 邮件/短信发送分支、发送失败相互隔离且不向外抛出、脱敏与模板。
 */
@ExtendWith(MockitoExtension.class)
class NotificationChannelDispatcherTest {

    private static final long USER_ID = 42L;
    private static final String TITLE = "您的投递有新进展";
    private static final String CONTENT = "您投递的 Java 后端工程师 职位已进入面试阶段。";
    private static final String MAIL_TEXT = "张三，您好：\n\n" + CONTENT
            + "\n\n——智聘云图（本邮件由系统自动发送，请勿直接回复）";

    @Mock
    private NotificationMailSender mailSender;
    @Mock
    private NotificationSmsSender smsSender;
    @Mock
    private UserContactClient userContactClient;

    private NotificationChannelDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = new NotificationChannelDispatcher(mailSender, smsSender, userContactClient);
    }

    @Test
    void dispatch_noChannelConfigured_skipsContactLookupAndSends() {
        when(mailSender.isConfigured()).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(false);

        dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

        verifyNoInteractions(userContactClient);
        verify(mailSender, never()).send(anyString(), anyString(), anyString());
        verify(smsSender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void dispatch_mailConfiguredAndNotExcluded_sendsMailOnly() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(false);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", null, "张三")));

        dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

        verify(mailSender).send("seeker@example.com", "[智聘云图] " + TITLE, MAIL_TEXT);
        verify(smsSender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void dispatch_mailExcludedCategory_skipsMailAndContactLookupWhenSmsDisabled() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.MESSAGE)).thenReturn(true);
        when(smsSender.isConfigured()).thenReturn(false);

        dispatcher.dispatch(USER_ID, "CHAT_MESSAGE", "新消息", "在吗");

        verifyNoInteractions(userContactClient);
        verify(mailSender, never()).send(anyString(), anyString(), anyString());
        verify(smsSender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void dispatch_mailExcludedButSmsEnabled_sendsOnlySms() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.MESSAGE)).thenReturn(true);
        when(smsSender.isConfigured()).thenReturn(true);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", "13800138000", "张三")));

        dispatcher.dispatch(USER_ID, "CHAT_MESSAGE", "新消息", "在吗");

        verify(mailSender, never()).send(anyString(), anyString(), anyString());
        verify(smsSender).send("13800138000", "新消息", "在吗");
    }

    @Test
    void dispatch_bothConfigured_sendsMailAndSms() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.OFFER)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(true);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", "13800138000", "张三")));

        dispatcher.dispatch(USER_ID, "OFFER_SENT", TITLE, CONTENT);

        verify(mailSender).send("seeker@example.com", "[智聘云图] " + TITLE, MAIL_TEXT);
        verify(smsSender).send("13800138000", TITLE, CONTENT);
    }

    @Test
    void dispatch_contactLookupEmpty_skipsBothChannels() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.SYSTEM)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(true);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.empty());

        dispatcher.dispatch(USER_ID, "PLATFORM_WARNING", TITLE, CONTENT);

        verify(mailSender, never()).send(anyString(), anyString(), anyString());
        verify(smsSender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void dispatch_emailBlank_skipsMailButSendsSms() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(true);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("   ", "13800138000", "张三")));

        dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

        verify(mailSender, never()).send(anyString(), anyString(), anyString());
        verify(smsSender).send("13800138000", TITLE, CONTENT);
    }

    @Test
    void dispatch_phoneBlank_skipsSmsButSendsMail() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(true);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", null, "张三")));

        dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

        verify(mailSender).send(eq("seeker@example.com"), eq("[智聘云图] " + TITLE), eq(MAIL_TEXT));
        verify(smsSender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void dispatch_mailThrows_stillSendsSmsAndDoesNotThrow() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(true);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", "13800138000", "张三")));
        doThrow(new RuntimeException("smtp down"))
                .when(mailSender).send(anyString(), anyString(), anyString());

        assertThatCode(() -> dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT))
                .doesNotThrowAnyException();

        verify(smsSender).send("13800138000", TITLE, CONTENT);
    }

    @Test
    void dispatch_smsThrows_doesNotThrow() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(true);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", "13800138000", "张三")));
        doThrow(new IllegalStateException("webhook 500"))
                .when(smsSender).send(anyString(), anyString(), anyString());

        assertThatCode(() -> dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT))
                .doesNotThrowAnyException();

        verify(mailSender).send("seeker@example.com", "[智聘云图] " + TITLE, MAIL_TEXT);
    }

    @Test
    void dispatch_contactClientThrows_swallowedAndNoSends() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(false);
        when(userContactClient.findContact(USER_ID)).thenThrow(new RuntimeException("boom"));

        assertThatCode(() -> dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT))
                .doesNotThrowAnyException();

        verify(mailSender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void dispatch_nullContentAndNickname_usesSafeDefaults() {
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.SYSTEM)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(false);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", null, null)));

        dispatcher.dispatch(USER_ID, "PLATFORM_WARNING", TITLE, null);

        ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailSender).send(eq("seeker@example.com"), eq("[智聘云图] " + TITLE), textCaptor.capture());
        assertThat(textCaptor.getValue()).isEqualTo(
                "用户，您好：\n\n\n\n——智聘云图（本邮件由系统自动发送，请勿直接回复）");
    }

    @Test
    void buildMailText_matchesTemplate() {
        assertThat(NotificationChannelDispatcher.buildMailText("李四", "正文内容"))
                .isEqualTo("李四，您好：\n\n正文内容\n\n——智聘云图（本邮件由系统自动发送，请勿直接回复）");
        assertThat(NotificationChannelDispatcher.buildMailText("  ", "正文内容"))
                .startsWith("用户，您好：");
    }

    @Test
    void maskEmail_masksLocalPart() {
        assertThat(NotificationChannelDispatcher.maskEmail("seeker@example.com")).isEqualTo("se***@example.com");
        assertThat(NotificationChannelDispatcher.maskEmail("a@b.com")).isEqualTo("a***@b.com");
        assertThat(NotificationChannelDispatcher.maskEmail(null)).isEmpty();
        assertThat(NotificationChannelDispatcher.maskEmail("no-at-sign")).isEqualTo("***");
    }

    @Test
    void maskPhone_masksMiddleDigits() {
        assertThat(NotificationChannelDispatcher.maskPhone("13800138000")).isEqualTo("138****8000");
        assertThat(NotificationChannelDispatcher.maskPhone("12345")).isEqualTo("1****5");
        assertThat(NotificationChannelDispatcher.maskPhone("1234")).isEqualTo("****");
        assertThat(NotificationChannelDispatcher.maskPhone(null)).isEmpty();
    }
}
