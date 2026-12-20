package com.zhipinyuntu.common.mq;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.trace.TraceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * EventPublisher 单测：信封结构（eventId/eventType/occurredAt/traceId/payload）、notifyUser 等价发布、
 * TraceContext 透传。
 */
class EventPublisherTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);

    private final EventPublisher publisher = new EventPublisher(kafkaTemplate, objectMapper);

    EventPublisherTest() {
        CompletableFuture<SendResult<String, String>> ok = CompletableFuture.completedFuture(null);
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(ok);
    }

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    void publish_sendsEnvelopeWithEventIdAsKeyAndJsonValue() throws Exception {
        publisher.publish("zpy.demo.event", "demo.event", java.util.Map.of("foo", "bar"));

        ArgumentCaptor<String> topicCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> valueCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(topicCaptor.capture(), keyCaptor.capture(), valueCaptor.capture());

        assertThat(topicCaptor.getValue()).isEqualTo("zpy.demo.event");
        JsonNode json = objectMapper.readTree(valueCaptor.getValue());
        String eventId = json.get("eventId").asText();
        assertThat(UUID.fromString(eventId)).isNotNull();
        assertThat(keyCaptor.getValue()).isEqualTo(eventId);
        assertThat(json.get("eventType").asText()).isEqualTo("demo.event");
        assertThat(OffsetDateTime.parse(json.get("occurredAt").asText())).isNotNull();
        assertThat(json.get("traceId").asText()).isNotBlank();
        assertThat(json.get("payload").get("foo").asText()).isEqualTo("bar");
    }

    @Test
    void publish_usesTraceContextWhenPresent() throws Exception {
        TraceContext.put("trace-abc-123");
        publisher.publish("zpy.demo.event", "demo.event", java.util.Map.of());

        ArgumentCaptor<String> valueCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(anyString(), anyString(), valueCaptor.capture());
        JsonNode json = objectMapper.readTree(valueCaptor.getValue());
        assertThat(json.get("traceId").asText()).isEqualTo("trace-abc-123");
    }

    @Test
    void notifyUser_publishesToNotifyTopicWithExpectedPayload() throws Exception {
        publisher.notifyUser(7L, "COMPANY_AUDIT", "企业认证通过", "某某科技 的企业认证已通过审核");

        ArgumentCaptor<String> topicCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> valueCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(topicCaptor.capture(), keyCaptor.capture(), valueCaptor.capture());

        assertThat(topicCaptor.getValue()).isEqualTo("zpy.notify.event");
        JsonNode json = objectMapper.readTree(valueCaptor.getValue());
        assertThat(keyCaptor.getValue()).isEqualTo(json.get("eventId").asText());
        assertThat(json.get("eventType").asText()).isEqualTo("notify.event");
        JsonNode payload = json.get("payload");
        assertThat(payload.get("userId").asLong()).isEqualTo(7L);
        assertThat(payload.get("type").asText()).isEqualTo("COMPANY_AUDIT");
        assertThat(payload.get("title").asText()).isEqualTo("企业认证通过");
        assertThat(payload.get("content").asText()).isEqualTo("某某科技 的企业认证已通过审核");
    }

    @Test
    void publish_eachCallGeneratesUniqueEventId() throws Exception {
        publisher.publish("zpy.demo.event", "demo.event", java.util.Map.of());
        publisher.publish("zpy.demo.event", "demo.event", java.util.Map.of());

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate, org.mockito.Mockito.times(2)).send(anyString(), keyCaptor.capture(), anyString());
        assertThat(keyCaptor.getAllValues()).hasSize(2);
        assertThat(keyCaptor.getAllValues().get(0)).isNotEqualTo(keyCaptor.getAllValues().get(1));
    }
}
