package com.zhipinyuntu.notify.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.notify.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * NotificationEventConsumer 单测：信封解析、eventId 幂等、非法/不完整消息与异常只记日志不抛出。
 */
@ExtendWith(MockitoExtension.class)
class NotificationEventConsumerTest {

    @Mock
    private NotificationService notificationService;

    private NotificationEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new NotificationEventConsumer(notificationService, new ObjectMapper());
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
    void onEvent_validEnvelope_insertsInAppNotification() {
        when(notificationService.createFromEvent("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过",
                "某某科技 的企业认证已通过审核")).thenReturn(true);

        consumer.onEvent(envelope("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过", "某某科技 的企业认证已通过审核"));

        verify(notificationService).createFromEvent("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过",
                "某某科技 的企业认证已通过审核");
    }

    @Test
    void onEvent_duplicateEventId_doesNotThrow() {
        when(notificationService.createFromEvent("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过", "内容"))
                .thenReturn(false);

        assertThatCode(() -> consumer.onEvent(envelope("evt-1", 42L, "COMPANY_AUDIT", "企业认证通过", "内容")))
                .doesNotThrowAnyException();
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
    }

    @Test
    void onEvent_malformedJson_loggedAndSwallowed() {
        assertThatCode(() -> consumer.onEvent("{not-json")).doesNotThrowAnyException();
        verifyNoInteractions(notificationService);
    }

    @Test
    void onEvent_blankOrNullMessage_ignoredWithoutThrowing() {
        assertThatCode(() -> consumer.onEvent(null)).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onEvent("   ")).doesNotThrowAnyException();
        verifyNoInteractions(notificationService);
    }

    @Test
    void onEvent_missingEventId_ignored() {
        String message = """
                {"eventType":"notify.event","payload":{"userId":42,"type":"COMPANY_AUDIT","title":"t","content":"c"}}
                """;
        assertThatCode(() -> consumer.onEvent(message)).doesNotThrowAnyException();
        verifyNoInteractions(notificationService);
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
    }

    @Test
    void onEvent_serviceException_loggedAndSwallowed() {
        when(notificationService.createFromEvent(anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> consumer.onEvent(envelope("evt-5", 42L, "COMPANY_AUDIT", "标题", "内容")))
                .doesNotThrowAnyException();
    }
}
