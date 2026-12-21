package com.zhipinyuntu.notify.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zhipinyuntu.notify.client.UserContactClient;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailSendException;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * NotificationChannelDispatcher 单测：未配置跳过（不查联系方式）、分类排除、邮箱/手机号为空跳过、
 * 邮件/短信发送分支、发送失败相互隔离且不向外抛出、脱敏与模板、异步分发（有界线程池 / 异常与拒绝不抛出）、
 * 失败日志不泄露明文邮箱 / 手机号。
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

    // ------------------------------------------------------------------ 异步分发

    @Test
    void dispatchAsync_delegatesToDispatchOnExecutor() {
        NotificationChannelDispatcher direct = new NotificationChannelDispatcher(
                mailSender, smsSender, userContactClient, Runnable::run);
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(false);
        when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                new UserContactClient.UserContact("seeker@example.com", null, "张三")));

        direct.dispatchAsync(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

        verify(mailSender).send("seeker@example.com", "[智聘云图] " + TITLE, MAIL_TEXT);
    }

    @Test
    void dispatchAsync_runsOnWorkerThreadAndCompletes() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        NotificationChannelDispatcher async = new NotificationChannelDispatcher(
                mailSender, smsSender, userContactClient, pool);
        try {
            when(mailSender.isConfigured()).thenReturn(true);
            when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
            when(smsSender.isConfigured()).thenReturn(false);
            when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                    new UserContactClient.UserContact("seeker@example.com", null, "张三")));

            async.dispatchAsync(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

            verify(mailSender, timeout(2_000)).send("seeker@example.com", "[智聘云图] " + TITLE, MAIL_TEXT);
        } finally {
            async.shutdown();
            assertThat(pool.isShutdown()).isTrue();
        }
    }

    @Test
    void dispatchAsync_executorRejects_loggedAndDroppedWithoutThrowing() {
        NotificationChannelDispatcher rejecting = new NotificationChannelDispatcher(
                mailSender, smsSender, userContactClient,
                command -> {
                    throw new RejectedExecutionException("queue full");
                });

        assertThatCode(() -> rejecting.dispatchAsync(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT))
                .doesNotThrowAnyException();

        verifyNoInteractions(userContactClient);
        verify(mailSender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void dispatchAsync_workerTaskFailure_swallowed() {
        NotificationChannelDispatcher direct = new NotificationChannelDispatcher(
                mailSender, smsSender, userContactClient, Runnable::run);
        when(mailSender.isConfigured()).thenReturn(true);
        when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
        when(smsSender.isConfigured()).thenReturn(false);
        when(userContactClient.findContact(USER_ID)).thenThrow(new RuntimeException("boom"));

        assertThatCode(() -> direct.dispatchAsync(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT))
                .doesNotThrowAnyException();
    }

    // ------------------------------------------------------------------ 失败日志脱敏

    @Test
    void mailFailureLog_doesNotLeakPlaintextAddressOrExceptionMessage() {
        Logger logger = (Logger) LoggerFactory.getLogger(NotificationChannelDispatcher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            when(mailSender.isConfigured()).thenReturn(true);
            when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
            when(smsSender.isConfigured()).thenReturn(false);
            when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                    new UserContactClient.UserContact("seeker@example.com", null, "张三")));
            doThrow(new MailSendException("Mail server connection failed; to: seeker@example.com"))
                    .when(mailSender).send(anyString(), anyString(), anyString());

            dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anyMatch(msg -> msg.contains("邮件通知发送失败") && msg.contains("MailSendException"));
            assertThat(messages).noneMatch(msg -> msg.contains("seeker@example.com"));
            assertThat(messages).anyMatch(msg -> msg.contains("se***@example.com"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void smsFailureLog_doesNotLeakPlaintextPhoneOrExceptionMessage() {
        Logger logger = (Logger) LoggerFactory.getLogger(NotificationChannelDispatcher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            when(mailSender.isConfigured()).thenReturn(false);
            when(smsSender.isConfigured()).thenReturn(true);
            when(userContactClient.findContact(USER_ID)).thenReturn(Optional.of(
                    new UserContactClient.UserContact(null, "13800138000", "张三")));
            doThrow(new IllegalStateException("webhook rejected phone 13800138000"))
                    .when(smsSender).send(anyString(), anyString(), anyString());

            dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT);

            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anyMatch(msg -> msg.contains("短信通知发送失败")
                    && msg.contains("IllegalStateException"));
            assertThat(messages).noneMatch(msg -> msg.contains("13800138000"));
            assertThat(messages).anyMatch(msg -> msg.contains("138****8000"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void contactLookupFailureLog_doesNotLeakExceptionMessageWithAddress() {
        Logger logger = (Logger) LoggerFactory.getLogger(NotificationChannelDispatcher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            when(mailSender.isConfigured()).thenReturn(true);
            when(mailSender.isExcluded(NotificationCategory.APPLICATION)).thenReturn(false);
            when(smsSender.isConfigured()).thenReturn(false);
            when(userContactClient.findContact(USER_ID))
                    .thenThrow(new RuntimeException("user lookup failed for seeker@example.com"));

            assertThatCode(() -> dispatcher.dispatch(USER_ID, "APPLICATION_STATUS", TITLE, CONTENT))
                    .doesNotThrowAnyException();

            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anyMatch(msg -> msg.contains("通知通道分发异常"));
            assertThat(messages).noneMatch(msg -> msg.contains("seeker@example.com"));
        } finally {
            logger.detachAppender(appender);
        }
    }
}
