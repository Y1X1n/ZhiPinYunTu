package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.hub.client.AiEvaluateClient;
import com.zhipinyuntu.hub.client.ApplicationClient;
import com.zhipinyuntu.hub.client.UpstreamException;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * MatchEvaluateProcessor 单测：幂等（重复 eventId 跳过）、6 步成功链路、AI 重试（1s/2s）与终失败、
 * 回写失败降级、match-status best-effort、非法消息忽略、异常不外抛。
 */
@ExtendWith(MockitoExtension.class)
class MatchEvaluateProcessorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Long> sleeps = new ArrayList<>();

    @Mock
    private HubTaskRepository hubTaskRepository;
    @Mock
    private ApplicationClient applicationClient;
    @Mock
    private AiEvaluateClient aiEvaluateClient;
    @Mock
    private AiQuotaGate quotaGate;

    private final AiQuotaGate aiQuotaGate = new AiQuotaGate(3, 1);
    private MatchEvaluateProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new MatchEvaluateProcessor(hubTaskRepository, applicationClient, aiEvaluateClient,
                objectMapper, sleeps::add, aiQuotaGate);
    }

    private static String envelope(String eventId, String traceId, String applicationId) {
        return """
                {"eventId":"%s","eventType":"application.submitted","occurredAt":"2026-12-21T10:00:00+08:00",
                 "traceId":"%s",
                 "payload":{"applicationId":%s,"seekerUserId":11,
                   "job":{"id":100,"title":"Java后端","companyName":"某某科技","description":"负责后端开发",
                     "profile":{"skills":["Java"],"dimensions":[],"summary":"s"},
                     "city":"上海","category":"Java","workType":"FULL_TIME","salaryMin":20000,"salaryMax":35000,
                     "salaryNegotiable":false,"experience":"3-5年","education":"本科","hrUserId":7},
                   "resume":{"id":"r-1","basic":{"name":"张三"},"skills":["Java","Spring Boot"]}}}
                """.formatted(eventId, traceId, applicationId);
    }

    private JsonNode aiResult() {
        try {
            return objectMapper.readTree("""
                    {"score":85,"dimensions":{"skill":90,"experience":80,"education":75,"salary":85,"city":95},
                     "reason":"技能与经验匹配"}
                    """);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void handle_duplicateEventId_skipsAllProcessing() {
        when(hubTaskRepository.insertIfAbsent(eq("MATCH_EVALUATE"), eq("1001"), eq("evt-1"), anyString(), eq("trace-1")))
                .thenReturn(Optional.empty());

        processor.handle(envelope("evt-1", "trace-1", "1001"));

        verifyNoInteractions(applicationClient, aiEvaluateClient);
        verify(hubTaskRepository, times(1)).insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString());
        verify(hubTaskRepository, times(0)).markDone(anyLong(), anyString());
        verify(hubTaskRepository, times(0)).markFailed(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_success_runsSixStepsInOrder() {
        when(hubTaskRepository.insertIfAbsent(eq("MATCH_EVALUATE"), eq("1001"), eq("evt-1"), anyString(), eq("trace-1")))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiEvaluateClient.evaluate(any(JsonNode.class), eq("trace-1"))).thenReturn(result);

        processor.handle(envelope("evt-1", "trace-1", "1001"));

        ArgumentCaptor<String> inputCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("MATCH_EVALUATE"), eq("1001"), eq("evt-1"),
                inputCaptor.capture(), eq("trace-1"));
        assertThat(inputCaptor.getValue()).contains("\"applicationId\":1001").contains("\"title\":\"Java后端\"");
        verify(applicationClient).matchStatus("1001", "trace-1");
        ArgumentCaptor<JsonNode> bodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(aiEvaluateClient).evaluate(bodyCaptor.capture(), eq("trace-1"));
        JsonNode body = bodyCaptor.getValue();
        assertThat(body.path("applicationId").asLong()).isEqualTo(1001L);
        JsonNode job = body.path("job");
        assertThat(job.path("title").asText()).isEqualTo("Java后端");
        assertThat(job.path("description").asText()).isEqualTo("负责后端开发");
        assertThat(job.path("city").asText()).isEqualTo("上海");
        assertThat(job.path("category").asText()).isEqualTo("Java");
        assertThat(job.path("experience").asText()).isEqualTo("3-5年");
        assertThat(job.path("education").asText()).isEqualTo("本科");
        assertThat(job.path("salaryMin").asInt()).isEqualTo(20000);
        assertThat(job.path("salaryMax").asInt()).isEqualTo(35000);
        assertThat(job.path("profile").path("skills").get(0).asText()).isEqualTo("Java");
        assertThat(job.has("hrUserId")).isFalse();
        assertThat(job.has("companyName")).isFalse();
        assertThat(job.has("workType")).isFalse();
        assertThat(body.path("resume").path("basic").path("name").asText()).isEqualTo("张三");
        verify(applicationClient).matchResultSuccess("1001", result, "trace-1");
        ArgumentCaptor<String> outputCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markDone(eq(10L), outputCaptor.capture());
        assertThat(outputCaptor.getValue()).contains("\"score\":85").contains("\"skill\":90");
        verify(hubTaskRepository, times(0)).markFailed(anyLong(), anyString());
        verify(hubTaskRepository, times(0)).incrementRetry(anyLong());
        verify(applicationClient, times(0)).matchResultFailure(anyString(), anyString(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_aiFailsTwiceThenSucceeds_retriesWithBackoff() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiEvaluateClient.evaluate(any(JsonNode.class), eq("trace-1")))
                .thenThrow(new UpstreamException("AI 超时"))
                .thenThrow(new UpstreamException("AI 上游失败"))
                .thenReturn(result);

        processor.handle(envelope("evt-1", "trace-1", "1001"));

        verify(aiEvaluateClient, times(3)).evaluate(any(JsonNode.class), eq("trace-1"));
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verify(hubTaskRepository, times(2)).incrementRetry(10L);
        verify(applicationClient).matchResultSuccess("1001", result, "trace-1");
        verify(hubTaskRepository).markDone(eq(10L), anyString());
        verify(hubTaskRepository, times(0)).markFailed(anyLong(), anyString());
        verify(applicationClient, times(0)).matchResultFailure(anyString(), anyString(), anyString());
    }

    @Test
    void handle_aiTerminalFailure_reportsFailureAndMarksTaskFailed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        when(aiEvaluateClient.evaluate(any(JsonNode.class), eq("trace-1")))
                .thenThrow(new UpstreamException("AI 超时（第 1 次）"))
                .thenThrow(new UpstreamException("AI 超时（第 2 次）"))
                .thenThrow(new UpstreamException("AI 超时（第 3 次）"));

        processor.handle(envelope("evt-1", "trace-1", "1001"));

        verify(aiEvaluateClient, times(3)).evaluate(any(JsonNode.class), eq("trace-1"));
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verify(hubTaskRepository, times(3)).incrementRetry(10L);
        verify(applicationClient).matchResultFailure("1001", "AI 超时（第 3 次）", "trace-1");
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("AI 超时（第 3 次）");
        verify(hubTaskRepository, times(0)).markDone(anyLong(), anyString());
        verify(applicationClient, times(0)).matchResultSuccess(anyString(), any(JsonNode.class), anyString());
    }

    @Test
    void handle_matchStatusFailure_isIgnoredAndProcessingContinues() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiEvaluateClient.evaluate(any(JsonNode.class), anyString())).thenReturn(result);
        org.mockito.Mockito.doThrow(new UpstreamException("application-service down"))
                .when(applicationClient).matchStatus("1001", "trace-1");

        processor.handle(envelope("evt-1", "trace-1", "1001"));

        verify(applicationClient).matchStatus("1001", "trace-1");
        verify(applicationClient).matchResultSuccess("1001", result, "trace-1");
        verify(hubTaskRepository).markDone(eq(10L), anyString());
    }

    @Test
    void handle_matchResultWriteFailure_marksTaskFailedAndReportsFailure() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiEvaluateClient.evaluate(any(JsonNode.class), anyString())).thenReturn(result);
        org.mockito.Mockito.doThrow(new UpstreamException("application-service match-result 失败: status=200 code=40030 message=投递记录不存在"))
                .when(applicationClient).matchResultSuccess("999999999", result, "trace-1");

        processor.handle(envelope("evt-1", "trace-1", "999999999"));

        verify(applicationClient).matchResultSuccess("999999999", result, "trace-1");
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(applicationClient).matchResultFailure(eq("999999999"), errorCaptor.capture(), eq("trace-1"));
        assertThat(errorCaptor.getValue()).contains("回写匹配结果失败");
        ArgumentCaptor<String> taskErrorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), taskErrorCaptor.capture());
        assertThat(taskErrorCaptor.getValue()).contains("回写匹配结果失败").contains("40030");
        verify(hubTaskRepository, times(0)).markDone(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_payloadMissingJobTitle_failsWithoutCallingAi() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        String bad = """
                {"eventId":"evt-2","eventType":"application.submitted","traceId":"trace-2",
                 "payload":{"applicationId":1002,"seekerUserId":11,"job":{"description":"无标题"}}}
                """;

        processor.handle(bad);

        verifyNoInteractions(aiEvaluateClient);
        verify(applicationClient).matchResultFailure(eq("1002"), org.mockito.ArgumentMatchers.contains("job.title"), eq("trace-2"));
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("job.title");
        assertThat(sleeps).containsExactly(1000L, 2000L);
    }

    @Test
    void handle_missingResume_failsWithoutCallingAi() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        String bad = """
                {"eventId":"evt-3","eventType":"application.submitted","traceId":"trace-3",
                 "payload":{"applicationId":1003,"job":{"title":"Java后端"}}}
                """;

        processor.handle(bad);

        verifyNoInteractions(aiEvaluateClient);
        verify(hubTaskRepository).markFailed(eq(10L), org.mockito.ArgumentMatchers.contains("resume"));
    }

    @Test
    void handle_invalidMessages_areIgnored() {
        processor.handle(null);
        processor.handle("   ");
        processor.handle("not-json");
        processor.handle("[1,2,3]");
        processor.handle("{\"eventType\":\"application.submitted\"}");
        processor.handle("{\"eventId\":\"evt-x\"}");
        processor.handle("{\"eventId\":\"evt-x\",\"payload\":{}}");
        processor.handle("{\"eventId\":\"evt-x\",\"payload\":{\"applicationId\":null}}");

        verifyNoInteractions(hubTaskRepository, applicationClient, aiEvaluateClient);
    }

    @Test
    void handle_dbInsertFailure_isSwallowed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> processor.handle(envelope("evt-1", "trace-1", "1001"))).doesNotThrowAnyException();

        verifyNoInteractions(applicationClient, aiEvaluateClient);
    }

    @Test
    void handle_nonNumericApplicationId_skipsApplicationCallbacks() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        when(aiEvaluateClient.evaluate(any(JsonNode.class), anyString())).thenThrow(new UpstreamException("boom"));

        processor.handle(envelope("evt-1", "trace-1", "\"app-abc\""));

        verifyNoInteractions(applicationClient);
        ArgumentCaptor<JsonNode> bodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(aiEvaluateClient, times(3)).evaluate(bodyCaptor.capture(), eq("trace-1"));
        assertThat(bodyCaptor.getValue().path("applicationId").asText()).isEqualTo("app-abc");
        verify(hubTaskRepository).markFailed(eq(10L), anyString());
    }

    @Test
    void handle_sanitizesUnsafeOrMissingTraceId() {
        when(hubTaskRepository.insertIfAbsent(eq("MATCH_EVALUATE"), eq("1001"), anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());

        processor.handle(envelope("evt-bad", "bad trace id!", "1001"));
        ArgumentCaptor<String> traceCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("MATCH_EVALUATE"), eq("1001"), eq("evt-bad"),
                anyString(), traceCaptor.capture());
        assertThat(traceCaptor.getValue()).isEqualTo("badtraceid");

        processor.handle(envelope("evt-none", "", "1001"));
        ArgumentCaptor<String> traceCaptor2 = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("MATCH_EVALUATE"), eq("1001"), eq("evt-none"),
                anyString(), traceCaptor2.capture());
        assertThat(traceCaptor2.getValue()).matches("[0-9a-f]{32}");
    }

    @Test
    void handle_minimalJobWithoutOptionalFields_stillBuildsValidBody() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiEvaluateClient.evaluate(any(JsonNode.class), eq("trace-min"))).thenReturn(result);
        String minimal = """
                {"eventId":"evt-min","eventType":"application.submitted","traceId":"trace-min",
                 "payload":{"applicationId":1004,"job":{"title":"前端开发"},"resume":{"id":"r-2","skills":["Vue"]}}}
                """;

        processor.handle(minimal);

        ArgumentCaptor<JsonNode> bodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(aiEvaluateClient).evaluate(bodyCaptor.capture(), eq("trace-min"));
        JsonNode job = bodyCaptor.getValue().path("job");
        assertThat(job.path("title").asText()).isEqualTo("前端开发");
        assertThat(job.has("description")).isFalse();
        assertThat(job.has("salaryMin")).isFalse();
        assertThat(job.has("profile")).isFalse();
        assertThat(bodyCaptor.getValue().path("resume").path("skills").get(0).asText()).isEqualTo("Vue");
        verify(hubTaskRepository).markDone(eq(10L), anyString());
    }

    @Test
    void handle_quotaAcquireTimeout_treatedAsAiFailureAndRetries() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        when(quotaGate.acquireTimeoutMs()).thenReturn(120L);
        when(quotaGate.acquire(false, 120L)).thenReturn(false);
        MatchEvaluateProcessor quotaProcessor = new MatchEvaluateProcessor(hubTaskRepository, applicationClient,
                aiEvaluateClient, objectMapper, sleeps::add, quotaGate);

        quotaProcessor.handle(envelope("evt-quota", "trace-quota", "1001"));

        verifyNoInteractions(aiEvaluateClient);
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verify(hubTaskRepository, times(3)).incrementRetry(10L);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("等待 AI 配额超时");
        verify(quotaGate, never()).release(false);
        verify(quotaGate, never()).release(true);
    }

    @Test
    void handle_usesLowPriorityQuotaAndReleasesAfterEachAiCall() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        when(quotaGate.acquireTimeoutMs()).thenReturn(120L);
        when(quotaGate.acquire(false, 120L)).thenReturn(true);
        when(aiEvaluateClient.evaluate(any(JsonNode.class), eq("trace-rel")))
                .thenThrow(new UpstreamException("AI down"));
        MatchEvaluateProcessor quotaProcessor = new MatchEvaluateProcessor(hubTaskRepository, applicationClient,
                aiEvaluateClient, objectMapper, sleeps::add, quotaGate);

        quotaProcessor.handle(envelope("evt-rel", "trace-rel", "1001"));

        verify(quotaGate, times(3)).acquire(false, 120L);
        verify(quotaGate, times(3)).release(false);
        verify(quotaGate, never()).acquire(true, 120L);
        verify(quotaGate, never()).release(true);
        verify(hubTaskRepository).markFailed(eq(10L), anyString());
    }
}
