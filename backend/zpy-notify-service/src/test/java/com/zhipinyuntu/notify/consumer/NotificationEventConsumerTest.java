package com.zhipinyuntu.notify.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import com.zhipinyuntu.notify.service.NotificationChannelDispatcher;
import com.zhipinyuntu.notify.service.NotificationPreferenceService;
import com.zhipinyuntu.notify.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * NotificationEventConsumer 单测：信封解析、eventId 幂等、非法/不完整消息、偏好跳过/放行、
 * 首次写入成功后 best-effort 通道分发与异常只记日志不抛出。
 */
@ExtendWith(MockitoExtension.class)
class NotificationEventConsumerTest {

    @Mock
    private NotificationService notificationService;

    @Mock
    private NotificationPreferenceService preferenceService;

    @Mock
    private NotificationChannelDispatcher channelDispatcher;

    private NotificationEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new NotificationEventConsumer(notificationService, new ObjectMapper(),
                preferenceService, channelDispatcher);
        lenient().when(preferenceService.isEnabled(anyLong(), any(NotificationCategory.class))).thenReturn(true);
    }

    private static String envelope(String eventId, long userId, String type, String title, String content) {
        return """
                {
                  "eventId": "%s",
                  "eventType": "notify.event",
                  "occurredAt": "2026-12-21T10:00:00+08:00",
                  "traceId": "trace-123",
                  "payload": { "userId": %d, "type": "%s", "title": "%s", "content": "%s" }
                }
                """.formatted(eventId, userId, type, title, content);
    }

    @Test
    void onEvent_validEnvelope_insertsInAppNotification_andDispatchesChannels() {
        when(notificationService.createFromEvent("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过",
                "某某科技 的企业认证已通过审核")).thenReturn(true);

        consumer.onEvent(envelope("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过", "某某科技 的企业认证已通过审核"));

        verify(preferenceService).isEnabled(42L, NotificationCategory.COMPANY);
        verify(notificationService).createFromEvent("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过",
                "某某科技 的企业认证已通过审核");
        verify(channelDispatcher).dispatchAsync(42L, "COMPANY_AUDIT", "企业认证通过", "某某科技 的企业认证已通过审核");
    }

    @Test
    void onEvent_preferenceDisabled_skipsInAppAndChannels() {
        when(preferenceService.isEnabled(42L, NotificationCategory.APPLICATION)).thenReturn(false);

        consumer.onEvent(envelope("evt-off", 42L, "APPLICATION_STATUS", "投递状态更新", "您的投递已被查看"));

        verify(preferenceService).isEnabled(42L, NotificationCategory.APPLICATION);
        verifyNoInteractions(notificationService);
        verifyNoInteractions(channelDispatcher);
    }

    @Test
    void onEvent_preferenceCheckedWithClassifiedCategory() {
        when(preferenceService.isEnabled(42L, NotificationCategory.OFFER)).thenReturn(false);

        consumer.onEvent(envelope("evt-offer", 42L, "OFFER_SENT", "收到 Offer", "恭喜"));

        verify(preferenceService).isEnabled(42L, NotificationCategory.OFFER);
        verify(notificationService, never()).createFromEvent(anyString(), anyLong(), anyString(), anyString(), any());
        verifyNoInteractions(channelDispatcher);
    }

    @Test
    void onEvent_preferenceEnabledFalse_smsAndMailNeverDispatched() {
        when(preferenceService.isEnabled(eq(42L), eq(NotificationCategory.MESSAGE))).thenReturn(false);

        consumer.onEvent(envelope("evt-chat", 42L, "CHAT_MESSAGE", "新消息", "你好"));

        verifyNoInteractions(notificationService);
        verifyNoInteractions(channelDispatcher);
    }

    @Test
    void onEvent_duplicateEventId_doesNotThrowAndDoesNotDispatch() {
        when(notificationService.createFromEvent("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过", "内容"))
                .thenReturn(false);

        assertThatCode(() -> consumer.onEvent(envelope("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过", "内容")))
                .doesNotThrowAnyException();

        verifyNoInteractions(channelDispatcher);
    }

    @Test
    void onEvent_dispatchThrows_loggedAndSwallowed() {
        when(notificationService.createFromEvent("evt-6", 42L, "SYSTEM_ALERT", "标题", "内容")).thenReturn(true);
        org.mockito.Mockito.doThrow(new RuntimeException("smtp down"))
                .when(channelDispatcher).dispatchAsync(42L, "SYSTEM_ALERT", "标题", "内容");

        assertThatCode(() -> consumer.onEvent(envelope("evt-6", 42L, "SYSTEM_ALERT", "标题", "内容")))
                .doesNotThrowAnyException();

        verify(notificationService).createFromEvent("evt-6", 42L, "SYSTEM_ALERT", "标题", "内容");
        verify(channelDispatcher).dispatchAsync(42L, "SYSTEM_ALERT", "标题", "内容");
    }

    @Test
    void onEvent_missingContent_passesNullContent() {
        when(notificationService.createFromEvent("evt-2", 7L, "JOB_REVIEW", "职位审核通过", null))
                .thenReturn(true);
        String message = """
                {"eventId":"evt-2","eventType":"notify.event","payload":{"userId":7,"type":"JOB_REVIEW","title":"职位审核通过"}}
                """;

        consumer.onEvent(message);

        verify(notificationService).createFromEvent("evt-2", 7L, "JOB_REVIEW", "职位审核通过", null);
        verify(channelDispatcher).dispatchAsync(7L, "JOB_REVIEW", "职位审核通过", null);
    }

    @Test
    void onEvent_malformedJson_loggedAndSwallowed() {
        assertThatCode(() -> consumer.onEvent("{not-json")).doesNotThrowAnyException();
        verifyNoInteractions(notificationService);
        verifyNoInteractions(preferenceService);
        verifyNoInteractions(channelDispatcher);
    }

    @Test
    void onEvent_blankOrNullMessage_ignoredWithoutThrowing() {
        assertThatCode(() -> consumer.onEvent(null)).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onEvent("   ")).doesNotThrowAnyException();
        verifyNoInteractions(notificationService);
        verifyNoInteractions(preferenceService);
    }

    @Test
    void onEvent_missingEventId_ignored() {
        String message = """
                {"eventType":"notify.event","payload":{"userId":42,"type":"COMPANY_AUDIT","title":"t","content":"c"}}
                """;
        assertThatCode(() -> consumer.onEvent(message)).doesNotThrowAnyException();
        verifyNoInteractions(notificationService);
        verifyNoInteractions(preferenceService);
    }

    @Test
    void onEvent_incompletePayload_ignored() {
        String missingUser = """
                {"eventId":"evt-3","payload":{"userId":0,"type":"COMPANY_AUDIT","title":"t","content":"c"}}
                """;
        String missingTitle = """
                {"eventId":"evt-4","payload":{"userId":42,"type":"COMPANY_AUDIT","content":"c"}}
                """;
        assertThatCode(() -> consumer.onEvent(missingUser)).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onEvent(missingTitle)).doesNotThrowAnyException();
        verifyNoInteractions(notificationService);
        verifyNoInteractions(preferenceService);
    }

    @Test
    void onEvent_serviceException_loggedAndSwallowed() {
        when(notificationService.createFromEvent(anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> consumer.onEvent(envelope("evt-5", 42L, "COMPANY_AUDIT", "标题", "内容")))
                .doesNotThrowAnyException();

        verifyNoInteractions(channelDispatcher);
    }

    @Test
    void onEvent_preferenceLookupException_failsOpenAndContinuesInAppAndChannels() {
        when(preferenceService.isEnabled(42L, NotificationCategory.SYSTEM))
                .thenThrow(new RuntimeException("db down"));
        when(notificationService.createFromEvent("evt-7", 42L, "PLATFORM_WARNING", "警告", "内容"))
                .thenReturn(true);

        assertThatCode(() -> consumer.onEvent(envelope("evt-7", 42L, "PLATFORM_WARNING", "警告", "内容")))
                .doesNotThrowAnyException();

        verify(notificationService).createFromEvent("evt-7", 42L, "PLATFORM_WARNING", "警告", "内容");
        verify(channelDispatcher).dispatchAsync(42L, "PLATFORM_WARNING", "警告", "内容");
    }

    @Test
    void onEvent_preferenceLookupException_duplicateEventStillSkipped() {
        when(preferenceService.isEnabled(42L, NotificationCategory.SYSTEM))
                .thenThrow(new RuntimeException("db down"));
        when(notificationService.createFromEvent("evt-8", 42L, "PLATFORM_WARNING", "警告", "内容"))
                .thenReturn(false);

        assertThatCode(() -> consumer.onEvent(envelope("evt-8", 42L, "PLATFORM_WARNING", "警告", "内容")))
                .doesNotThrowAnyException();

        verifyNoInteractions(channelDispatcher);
    }
}
