package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.hub.client.AiInterviewClient;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * InterviewQuestionsProcessor 单测：幂等（重复 eventId 跳过）、出题成功 + 回写 + markDone、AI 重试（1s/2s）与终失败、
 * 回写失败、载荷校验失败不调 AI、非法消息忽略、异常不外抛。
 */
@ExtendWith(MockitoExtension.class)
class InterviewQuestionsProcessorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Long> sleeps = new ArrayList<>();

    @Mock
    private HubTaskRepository hubTaskRepository;
    @Mock
    private ApplicationClient applicationClient;
    @Mock
    private AiInterviewClient aiInterviewClient;
    @Mock
    private AiQuotaGate quotaGate;

    private final AiQuotaGate aiQuotaGate = new AiQuotaGate(3, 1);
    private InterviewQuestionsProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new InterviewQuestionsProcessor(hubTaskRepository, applicationClient, aiInterviewClient,
                objectMapper, sleeps::add, aiQuotaGate);
    }

    private static String envelope(String eventId, String traceId, String inviteId) {
        return """
                {"eventId":"%s","eventType":"interview.confirmed","occurredAt":"2026-12-21T10:00:00+08:00",
                 "traceId":"%s",
                 "payload":{"inviteId":%s,"applicationId":1001,
                   "job":{"title":"Java后端","description":"负责后端开发",
                     "profile":{"skills":["Java"],"dimensions":[],"summary":"s"},
                     "city":"上海","category":"Java","experience":"3-5年","education":"本科"},
                   "resume":{"id":"r-1","basic":{"name":"张三"},"skills":["Java","Spring Boot"]},
                   "focus":"Java基础与项目经验"}}
                """.formatted(eventId, traceId, inviteId);
    }

    private JsonNode aiResult() {
        try {
            return objectMapper.readTree("""
                    {"questions":[
                      {"index":0,"text":"请介绍 JVM 内存模型","dimension":"专业能力","difficulty":"MEDIUM"},
                      {"index":1,"text":"讲一个你主导的项目","dimension":"经验匹配","difficulty":"HARD"}
                    ]}
                    """);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void handle_duplicateEventId_skipsAllProcessing() {
        when(hubTaskRepository.insertIfAbsent(eq("INTERVIEW_QUESTIONS"), eq("500"), eq("evt-i1"), anyString(),
                eq("trace-q1"))).thenReturn(Optional.empty());

        processor.handle(envelope("evt-i1", "trace-q1", "500"));

        verifyNoInteractions(applicationClient, aiInterviewClient);
        verify(hubTaskRepository, times(1)).insertIfAbsent(anyString(), anyString(), anyString(), anyString(),
                anyString());
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_success_callsAiThenPutsQuestionsAndMarksDone() {
        when(hubTaskRepository.insertIfAbsent(eq("INTERVIEW_QUESTIONS"), eq("500"), eq("evt-i1"), anyString(),
                eq("trace-q1"))).thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiInterviewClient.questions(any(JsonNode.class), eq("trace-q1"))).thenReturn(result);

        processor.handle(envelope("evt-i1", "trace-q1", "500"));

        ArgumentCaptor<String> inputCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("INTERVIEW_QUESTIONS"), eq("500"), eq("evt-i1"),
                inputCaptor.capture(), eq("trace-q1"));
        assertThat(inputCaptor.getValue()).contains("\"inviteId\":500").contains("\"title\":\"Java后端\"");
        ArgumentCaptor<JsonNode> bodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(aiInterviewClient).questions(bodyCaptor.capture(), eq("trace-q1"));
        JsonNode body = bodyCaptor.getValue();
        JsonNode job = body.path("job");
        assertThat(job.path("title").asText()).isEqualTo("Java后端");
        assertThat(job.path("description").asText()).isEqualTo("负责后端开发");
        assertThat(job.path("city").asText()).isEqualTo("上海");
        assertThat(job.path("category").asText()).isEqualTo("Java");
        assertThat(job.path("experience").asText()).isEqualTo("3-5年");
        assertThat(job.path("education").asText()).isEqualTo("本科");
        assertThat(job.path("profile").path("skills").get(0).asText()).isEqualTo("Java");
        assertThat(body.path("resume").path("basic").path("name").asText()).isEqualTo("张三");
        assertThat(body.path("focus").asText()).isEqualTo("Java基础与项目经验");
        verify(applicationClient).putInterviewQuestions(eq("500"), eq(result.get("questions")), eq("trace-q1"));
        ArgumentCaptor<String> outputCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markDone(eq(10L), outputCaptor.capture());
        assertThat(outputCaptor.getValue()).contains("\"questionCount\":2");
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        verify(hubTaskRepository, never()).incrementRetry(anyLong());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_aiFailsTwiceThenSucceeds_retriesWithBackoff() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiInterviewClient.questions(any(JsonNode.class), eq("trace-q1")))
                .thenThrow(new UpstreamException("AI 面试出题失败: status=504"))
                .thenThrow(new UpstreamException("AI 面试出题失败: status=502"))
                .thenReturn(result);

        processor.handle(envelope("evt-i1", "trace-q1", "500"));

        verify(aiInterviewClient, times(3)).questions(any(JsonNode.class), eq("trace-q1"));
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verify(hubTaskRepository, times(2)).incrementRetry(10L);
        verify(applicationClient).putInterviewQuestions(eq("500"), eq(result.get("questions")), eq("trace-q1"));
        verify(hubTaskRepository).markDone(eq(10L), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    @Test
    void handle_aiTerminalFailure_marksTaskFailedAndDoesNotWriteQuestions() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        when(aiInterviewClient.questions(any(JsonNode.class), eq("trace-q1")))
                .thenThrow(new UpstreamException("AI 超时（第 1 次）"))
                .thenThrow(new UpstreamException("AI 超时（第 2 次）"))
                .thenThrow(new UpstreamException("AI 超时（第 3 次）"));

        processor.handle(envelope("evt-i1", "trace-q1", "500"));

        verify(aiInterviewClient, times(3)).questions(any(JsonNode.class), eq("trace-q1"));
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verify(hubTaskRepository, times(3)).incrementRetry(10L);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("AI 超时（第 3 次）");
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
        verifyNoInteractions(applicationClient);
    }

    @Test
    void handle_putQuestionsFailure_marksTaskFailed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiInterviewClient.questions(any(JsonNode.class), eq("trace-q1"))).thenReturn(result);
        doThrow(new UpstreamException("application-service interview-questions 失败: status=200 code=40041"))
                .when(applicationClient).putInterviewQuestions(eq("500"), any(JsonNode.class), eq("trace-q1"));

        processor.handle(envelope("evt-i1", "trace-q1", "500"));

        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("回写面试题失败").contains("40041");
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_payloadMissingJobTitle_failsWithoutCallingAiOrSleeping() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        String bad = """
                {"eventId":"evt-2","eventType":"interview.confirmed","traceId":"trace-2",
                 "payload":{"inviteId":501,"applicationId":1002,"job":{"description":"无标题"},
                   "resume":{"id":"r-1"}}}
                """;

        processor.handle(bad);

        verifyNoInteractions(aiInterviewClient, applicationClient);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("job.title");
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_payloadMissingResume_failsWithoutCallingAi() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        String bad = """
                {"eventId":"evt-3","eventType":"interview.confirmed","traceId":"trace-3",
                 "payload":{"inviteId":502,"applicationId":1003,"job":{"title":"Java后端"}}}
                """;

        processor.handle(bad);

        verifyNoInteractions(aiInterviewClient, applicationClient);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("resume");
    }

    @Test
    void handle_invalidMessages_areIgnored() {
        processor.handle(null);
        processor.handle("   ");
        processor.handle("not-json");
        processor.handle("[1,2,3]");
        processor.handle("{\"eventType\":\"interview.confirmed\"}");
        processor.handle("{\"eventId\":\"evt-x\"}");
        processor.handle("{\"eventId\":\"evt-x\",\"payload\":{}}");
        processor.handle("{\"eventId\":\"evt-x\",\"payload\":{\"inviteId\":null}}");

        verifyNoInteractions(hubTaskRepository, applicationClient, aiInterviewClient);
    }

    @Test
    void handle_dbInsertFailure_isSwallowed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> processor.handle(envelope("evt-i1", "trace-q1", "500"))).doesNotThrowAnyException();

        verifyNoInteractions(applicationClient, aiInterviewClient);
    }

    @Test
    void handle_sanitizesUnsafeOrMissingTraceId() {
        when(hubTaskRepository.insertIfAbsent(eq("INTERVIEW_QUESTIONS"), eq("500"), anyString(), anyString(),
                anyString())).thenReturn(Optional.empty());

        processor.handle(envelope("evt-bad", "bad trace id!", "500"));
        ArgumentCaptor<String> traceCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("INTERVIEW_QUESTIONS"), eq("500"), eq("evt-bad"),
                anyString(), traceCaptor.capture());
        assertThat(traceCaptor.getValue()).isEqualTo("badtraceid");

        processor.handle(envelope("evt-none", "", "500"));
        ArgumentCaptor<String> traceCaptor2 = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("INTERVIEW_QUESTIONS"), eq("500"), eq("evt-none"),
                anyString(), traceCaptor2.capture());
        assertThat(traceCaptor2.getValue()).matches("[0-9a-f]{32}");
    }

    @Test
    void handle_minimalJobWithoutOptionalFields_stillBuildsValidBody() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        JsonNode result = aiResult();
        when(aiInterviewClient.questions(any(JsonNode.class), eq("trace-min"))).thenReturn(result);
        String minimal = """
                {"eventId":"evt-min","eventType":"interview.confirmed","traceId":"trace-min",
                 "payload":{"inviteId":503,"applicationId":1004,"job":{"title":"前端开发"},
                   "resume":{"id":"r-2","skills":["Vue"]}}}
                """;

        processor.handle(minimal);

        ArgumentCaptor<JsonNode> bodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(aiInterviewClient).questions(bodyCaptor.capture(), eq("trace-min"));
        JsonNode body = bodyCaptor.getValue();
        assertThat(body.path("job").path("title").asText()).isEqualTo("前端开发");
        assertThat(body.path("job").has("description")).isFalse();
        assertThat(body.path("job").has("profile")).isFalse();
        assertThat(body.has("focus")).isFalse();
        assertThat(body.path("resume").path("skills").get(0).asText()).isEqualTo("Vue");
        verify(hubTaskRepository).markDone(eq(10L), anyString());
    }

    @Test
    void handle_quotaAcquireTimeout_treatedAsAiFailureAndRetries() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        when(quotaGate.acquireTimeoutMs()).thenReturn(120L);
        when(quotaGate.acquire(true, 120L)).thenReturn(false);
        InterviewQuestionsProcessor quotaProcessor = new InterviewQuestionsProcessor(hubTaskRepository,
                applicationClient, aiInterviewClient, objectMapper, sleeps::add, quotaGate);

        quotaProcessor.handle(envelope("evt-quota", "trace-quota", "500"));

        verifyNoInteractions(aiInterviewClient, applicationClient);
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verify(hubTaskRepository, times(3)).incrementRetry(10L);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(10L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("等待 AI 配额超时");
        verify(quotaGate, never()).release(true);
        verify(quotaGate, never()).release(false);
    }

    @Test
    void handle_usesHighPriorityQuotaAndReleasesAfterAiCall() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(10L));
        when(quotaGate.acquireTimeoutMs()).thenReturn(120L);
        when(quotaGate.acquire(true, 120L)).thenReturn(true);
        JsonNode result = aiResult();
        when(aiInterviewClient.questions(any(JsonNode.class), eq("trace-hi"))).thenReturn(result);
        InterviewQuestionsProcessor quotaProcessor = new InterviewQuestionsProcessor(hubTaskRepository,
                applicationClient, aiInterviewClient, objectMapper, sleeps::add, quotaGate);

        quotaProcessor.handle(envelope("evt-hi", "trace-hi", "500"));

        verify(quotaGate, times(1)).acquire(true, 120L);
        verify(quotaGate, times(1)).release(true);
        verify(quotaGate, never()).acquire(false, 120L);
        verify(quotaGate, never()).release(false);
        verify(hubTaskRepository).markDone(eq(10L), anyString());
    }
}
