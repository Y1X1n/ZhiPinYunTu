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
 * InterviewEvaluateProcessor 单测：幂等（重复 eventId 跳过）、逐题评分 + 报告 + 回写成功链路、单题评分重试 1 次 /
 * 报告重试 2 次（1s/2s）、任意终失败不调用 report 接口、回写失败、载荷校验失败、非法消息忽略、异常不外抛。
 */
@ExtendWith(MockitoExtension.class)
class InterviewEvaluateProcessorTest {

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
    private InterviewEvaluateProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new InterviewEvaluateProcessor(hubTaskRepository, applicationClient, aiInterviewClient,
                objectMapper, sleeps::add, aiQuotaGate);
    }

    private static String envelope(String eventId, String traceId, String inviteId) {
        return """
                {"eventId":"%s","eventType":"interview.completed","occurredAt":"2026-12-21T11:00:00+08:00",
                 "traceId":"%s",
                 "payload":{"inviteId":%s,"applicationId":1001,"job":{"title":"Java后端"},
                   "resume":{"id":"r-1","basic":{"name":"张三"},"skills":["Java"]},
                   "items":[
                     {"index":0,"question":"请介绍 JVM 内存模型","dimension":"专业能力","answer":"堆、栈、方法区",
                      "followupQuestion":"那垃圾回收算法呢？","followupAnswer":"G1 按 Region 管理"},
                     {"index":1,"question":"讲一个你主导的项目","dimension":"经验匹配","answer":"主导了匹配服务"}
                   ]}}
                """.formatted(eventId, traceId, inviteId);
    }

    private JsonNode scoreResult(JsonNode requestBody) {
        int index = requestBody.path("question").path("index").asInt();
        try {
            if (index == 0) {
                return objectMapper.readTree("""
                        {"dimension":"专业能力","score":85,"coveredPoints":["JVM 内存结构","GC 算法"],"comment":"回答清晰且有细节"}
                        """);
            }
            return objectMapper.readTree("""
                    {"dimension":"经验匹配","score":75,"coveredPoints":[],"comment":"项目描述尚可但缺少量化结果"}
                    """);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private JsonNode reportResult() {
        try {
            return objectMapper.readTree("""
                    {"overallScore":80,"dimensionScores":[{"dimension":"专业能力","score":85},{"dimension":"经验匹配","score":75}],
                     "strengths":["基础扎实"],"risks":["项目量化不足"],"suggestion":"HIRE","summary":"整体表现良好"}
                    """);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void handle_duplicateEventId_skipsAllProcessing() {
        when(hubTaskRepository.insertIfAbsent(eq("INTERVIEW_EVALUATE"), eq("500"), eq("evt-e1"), anyString(),
                eq("trace-e1"))).thenReturn(Optional.empty());

        processor.handle(envelope("evt-e1", "trace-e1", "500"));

        verifyNoInteractions(applicationClient, aiInterviewClient);
        verify(hubTaskRepository, times(1)).insertIfAbsent(anyString(), anyString(), anyString(), anyString(),
                anyString());
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_success_scoresEachItemBuildsReportAndPostsResult() {
        when(hubTaskRepository.insertIfAbsent(eq("INTERVIEW_EVALUATE"), eq("500"), eq("evt-e1"), anyString(),
                eq("trace-e1"))).thenReturn(Optional.of(20L));
        when(aiInterviewClient.score(any(JsonNode.class), eq("trace-e1")))
                .thenAnswer(invocation -> scoreResult(invocation.getArgument(0)));
        JsonNode report = reportResult();
        when(aiInterviewClient.report(any(JsonNode.class), eq("trace-e1"))).thenReturn(report);

        processor.handle(envelope("evt-e1", "trace-e1", "500"));

        ArgumentCaptor<String> inputCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("INTERVIEW_EVALUATE"), eq("500"), eq("evt-e1"),
                inputCaptor.capture(), eq("trace-e1"));
        assertThat(inputCaptor.getValue()).contains("\"inviteId\":500").contains("请介绍 JVM 内存模型");
        // 逐题评分：2 次，请求体按契约组装
        ArgumentCaptor<JsonNode> scoreBodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(aiInterviewClient, times(2)).score(scoreBodyCaptor.capture(), eq("trace-e1"));
        List<JsonNode> scoreBodies = scoreBodyCaptor.getAllValues();
        JsonNode first = scoreBodies.get(0);
        assertThat(first.path("question").path("index").asInt()).isZero();
        assertThat(first.path("question").path("text").asText()).isEqualTo("请介绍 JVM 内存模型");
        assertThat(first.path("question").path("dimension").asText()).isEqualTo("专业能力");
        assertThat(first.path("answer").asText()).isEqualTo("堆、栈、方法区");
        assertThat(first.path("followupQuestion").asText()).isEqualTo("那垃圾回收算法呢？");
        assertThat(first.path("followupAnswer").asText()).isEqualTo("G1 按 Region 管理");
        JsonNode second = scoreBodies.get(1);
        assertThat(second.path("question").path("index").asInt()).isEqualTo(1);
        assertThat(second.path("answer").asText()).isEqualTo("主导了匹配服务");
        assertThat(second.has("followupQuestion")).isFalse();
        assertThat(second.has("followupAnswer")).isFalse();
        // 报告请求体
        ArgumentCaptor<JsonNode> reportBodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(aiInterviewClient).report(reportBodyCaptor.capture(), eq("trace-e1"));
        JsonNode reportBody = reportBodyCaptor.getValue();
        assertThat(reportBody.path("jobTitle").asText()).isEqualTo("Java后端");
        assertThat(reportBody.path("candidateName").asText()).isEqualTo("张三");
        JsonNode items = reportBody.path("items");
        assertThat(items.isArray()).isTrue();
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).path("question").asText()).isEqualTo("请介绍 JVM 内存模型");
        assertThat(items.get(0).path("followupQuestion").asText()).isEqualTo("那垃圾回收算法呢？");
        assertThat(items.get(0).path("score").path("dimension").asText()).isEqualTo("专业能力");
        assertThat(items.get(0).path("score").path("score").asInt()).isEqualTo(85);
        assertThat(items.get(0).path("score").path("comment").asText()).isEqualTo("回答清晰且有细节");
        assertThat(items.get(1).path("score").path("dimension").asText()).isEqualTo("经验匹配");
        assertThat(items.get(1).path("score").path("score").asInt()).isEqualTo(75);
        assertThat(items.get(1).has("followupQuestion")).isFalse();
        // 回写 application-service
        ArgumentCaptor<JsonNode> reportCaptor = ArgumentCaptor.forClass(JsonNode.class);
        ArgumentCaptor<JsonNode> itemScoresCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(applicationClient).postInterviewReport(eq("500"), reportCaptor.capture(), itemScoresCaptor.capture(),
                eq("trace-e1"));
        assertThat(reportCaptor.getValue().path("overallScore").asInt()).isEqualTo(80);
        JsonNode itemScores = itemScoresCaptor.getValue();
        assertThat(itemScores.isArray()).isTrue();
        assertThat(itemScores.size()).isEqualTo(2);
        assertThat(itemScores.get(0).path("index").asInt()).isZero();
        assertThat(itemScores.get(0).path("dimension").asText()).isEqualTo("专业能力");
        assertThat(itemScores.get(0).path("score").asInt()).isEqualTo(85);
        assertThat(itemScores.get(0).path("comment").asText()).isEqualTo("回答清晰且有细节");
        assertThat(itemScores.get(0).path("coveredPoints").size()).isEqualTo(2);
        assertThat(itemScores.get(1).path("index").asInt()).isEqualTo(1);
        assertThat(itemScores.get(1).path("coveredPoints").isArray()).isTrue();
        assertThat(itemScores.get(1).path("coveredPoints").size()).isZero();
        ArgumentCaptor<String> outputCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markDone(eq(20L), outputCaptor.capture());
        assertThat(outputCaptor.getValue()).contains("\"overallScore\":80");
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        verify(hubTaskRepository, never()).incrementRetry(anyLong());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_itemScoreFailsOnceThenSucceeds_retriesOnceAndContinues() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        when(aiInterviewClient.score(any(JsonNode.class), eq("trace-e1")))
                .thenThrow(new UpstreamException("AI 作答评分失败: status=504"))
                .thenAnswer(invocation -> scoreResult(invocation.getArgument(0)));
        JsonNode report = reportResult();
        when(aiInterviewClient.report(any(JsonNode.class), eq("trace-e1"))).thenReturn(report);

        processor.handle(envelope("evt-e1", "trace-e1", "500"));

        verify(aiInterviewClient, times(3)).score(any(JsonNode.class), eq("trace-e1"));
        assertThat(sleeps).containsExactly(1000L);
        verify(hubTaskRepository, times(1)).incrementRetry(20L);
        verify(applicationClient).postInterviewReport(eq("500"), any(JsonNode.class), any(JsonNode.class),
                eq("trace-e1"));
        verify(hubTaskRepository).markDone(eq(20L), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    @Test
    void handle_itemScoreTerminalFailure_marksFailedWithoutReportOrCallback() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        when(aiInterviewClient.score(any(JsonNode.class), eq("trace-e1")))
                .thenThrow(new UpstreamException("AI 作答评分失败: status=502"))
                .thenThrow(new UpstreamException("AI 作答评分失败: status=502"));

        processor.handle(envelope("evt-e1", "trace-e1", "500"));

        verify(aiInterviewClient, times(2)).score(any(JsonNode.class), eq("trace-e1"));
        assertThat(sleeps).containsExactly(1000L);
        verify(hubTaskRepository, times(2)).incrementRetry(20L);
        verifyNoInteractions(applicationClient);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(20L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("第 1 题评分失败").contains("status=502");
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void handle_reportFailsTwiceThenSucceeds_retriesWithBackoff() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        when(aiInterviewClient.score(any(JsonNode.class), eq("trace-e1")))
                .thenAnswer(invocation -> scoreResult(invocation.getArgument(0)));
        JsonNode report = reportResult();
        when(aiInterviewClient.report(any(JsonNode.class), eq("trace-e1")))
                .thenThrow(new UpstreamException("AI 面试评估报告失败: status=504"))
                .thenThrow(new UpstreamException("AI 面试评估报告失败: status=502"))
                .thenReturn(report);

        processor.handle(envelope("evt-e1", "trace-e1", "500"));

        verify(aiInterviewClient, times(3)).report(any(JsonNode.class), eq("trace-e1"));
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verify(hubTaskRepository, times(2)).incrementRetry(20L);
        verify(applicationClient).postInterviewReport(eq("500"), any(JsonNode.class), any(JsonNode.class),
                eq("trace-e1"));
        verify(hubTaskRepository).markDone(eq(20L), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    @Test
    void handle_reportTerminalFailure_marksFailedWithoutCallback() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        when(aiInterviewClient.score(any(JsonNode.class), eq("trace-e1")))
                .thenAnswer(invocation -> scoreResult(invocation.getArgument(0)));
        when(aiInterviewClient.report(any(JsonNode.class), eq("trace-e1")))
                .thenThrow(new UpstreamException("报告超时（第 1 次）"))
                .thenThrow(new UpstreamException("报告超时（第 2 次）"))
                .thenThrow(new UpstreamException("报告超时（第 3 次）"));

        processor.handle(envelope("evt-e1", "trace-e1", "500"));

        verify(aiInterviewClient, times(3)).report(any(JsonNode.class), eq("trace-e1"));
        assertThat(sleeps).containsExactly(1000L, 2000L);
        verifyNoInteractions(applicationClient);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(20L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("评估报告生成失败").contains("报告超时（第 3 次）");
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void handle_postReportFailure_marksFailed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        when(aiInterviewClient.score(any(JsonNode.class), eq("trace-e1")))
                .thenAnswer(invocation -> scoreResult(invocation.getArgument(0)));
        JsonNode report = reportResult();
        when(aiInterviewClient.report(any(JsonNode.class), eq("trace-e1"))).thenReturn(report);
        doThrow(new UpstreamException("application-service interview-report 失败: status=200 code=40040"))
                .when(applicationClient).postInterviewReport(eq("500"), any(JsonNode.class), any(JsonNode.class),
                        eq("trace-e1"));

        processor.handle(envelope("evt-e1", "trace-e1", "500"));

        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(20L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("回写评估报告失败").contains("40040");
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_payloadMissingItems_marksFailedWithoutAiCall() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        String bad = """
                {"eventId":"evt-2","eventType":"interview.completed","traceId":"trace-2",
                 "payload":{"inviteId":501,"applicationId":1002,"job":{"title":"Java后端"},"items":[]}}
                """;

        processor.handle(bad);

        verifyNoInteractions(aiInterviewClient, applicationClient);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(20L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("items");
        assertThat(sleeps).isEmpty();
    }

    @Test
    void handle_payloadMissingJobTitle_marksFailedWithoutAiCall() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        String bad = """
                {"eventId":"evt-3","eventType":"interview.completed","traceId":"trace-3",
                 "payload":{"inviteId":502,"applicationId":1003,
                   "items":[{"index":0,"question":"q","dimension":"专业能力","answer":"a"}]}}
                """;

        processor.handle(bad);

        verifyNoInteractions(aiInterviewClient, applicationClient);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(20L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("job.title");
    }

    @Test
    void handle_itemMissingQuestion_marksFailedWithoutAiCall() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        String bad = """
                {"eventId":"evt-4","eventType":"interview.completed","traceId":"trace-4",
                 "payload":{"inviteId":503,"applicationId":1004,"job":{"title":"Java后端"},
                   "items":[{"index":0,"dimension":"专业能力","answer":"a"}]}}
                """;

        processor.handle(bad);

        verifyNoInteractions(aiInterviewClient, applicationClient);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(20L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("question");
    }

    @Test
    void handle_invalidMessages_areIgnored() {
        processor.handle(null);
        processor.handle("   ");
        processor.handle("not-json");
        processor.handle("[1,2,3]");
        processor.handle("{\"eventType\":\"interview.completed\"}");
        processor.handle("{\"eventId\":\"evt-x\"}");
        processor.handle("{\"eventId\":\"evt-x\",\"payload\":{}}");
        processor.handle("{\"eventId\":\"evt-x\",\"payload\":{\"inviteId\":null}}");

        verifyNoInteractions(hubTaskRepository, applicationClient, aiInterviewClient);
    }

    @Test
    void handle_dbInsertFailure_isSwallowed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> processor.handle(envelope("evt-e1", "trace-e1", "500"))).doesNotThrowAnyException();

        verifyNoInteractions(applicationClient, aiInterviewClient);
    }

    @Test
    void handle_sanitizesUnsafeOrMissingTraceId() {
        when(hubTaskRepository.insertIfAbsent(eq("INTERVIEW_EVALUATE"), eq("500"), anyString(), anyString(),
                anyString())).thenReturn(Optional.empty());

        processor.handle(envelope("evt-bad", "bad trace id!", "500"));
        ArgumentCaptor<String> traceCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("INTERVIEW_EVALUATE"), eq("500"), eq("evt-bad"),
                anyString(), traceCaptor.capture());
        assertThat(traceCaptor.getValue()).isEqualTo("badtraceid");

        processor.handle(envelope("evt-none", "", "500"));
        ArgumentCaptor<String> traceCaptor2 = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("INTERVIEW_EVALUATE"), eq("500"), eq("evt-none"),
                anyString(), traceCaptor2.capture());
        assertThat(traceCaptor2.getValue()).matches("[0-9a-f]{32}");
    }

    @Test
    void handle_usesHighPriorityQuotaAroundEveryScoreAndReportCall() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        when(quotaGate.acquireTimeoutMs()).thenReturn(120L);
        when(quotaGate.acquire(true, 120L)).thenReturn(true);
        when(aiInterviewClient.score(any(JsonNode.class), eq("trace-e1")))
                .thenAnswer(invocation -> scoreResult(invocation.getArgument(0)));
        when(aiInterviewClient.report(any(JsonNode.class), eq("trace-e1"))).thenReturn(reportResult());
        InterviewEvaluateProcessor quotaProcessor = new InterviewEvaluateProcessor(hubTaskRepository,
                applicationClient, aiInterviewClient, objectMapper, sleeps::add, quotaGate);

        quotaProcessor.handle(envelope("evt-e1", "trace-e1", "500"));

        // 2 次逐题评分 + 1 次报告 = 3 次高优先级配额获取/释放
        verify(quotaGate, times(3)).acquire(true, 120L);
        verify(quotaGate, times(3)).release(true);
        verify(quotaGate, never()).acquire(false, 120L);
        verify(quotaGate, never()).release(false);
        verify(hubTaskRepository).markDone(eq(20L), anyString());
        verify(applicationClient).postInterviewReport(eq("500"), any(JsonNode.class), any(JsonNode.class),
                eq("trace-e1"));
    }

    @Test
    void handle_quotaAcquireTimeoutOnScore_treatedAsScoreFailureAndRetriesOnce() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(20L));
        when(quotaGate.acquireTimeoutMs()).thenReturn(120L);
        when(quotaGate.acquire(true, 120L)).thenReturn(false);
        InterviewEvaluateProcessor quotaProcessor = new InterviewEvaluateProcessor(hubTaskRepository,
                applicationClient, aiInterviewClient, objectMapper, sleeps::add, quotaGate);

        quotaProcessor.handle(envelope("evt-e1", "trace-e1", "500"));

        verifyNoInteractions(aiInterviewClient, applicationClient);
        assertThat(sleeps).containsExactly(1000L);
        verify(hubTaskRepository, times(2)).incrementRetry(20L);
        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(20L), errorCaptor.capture());
        assertThat(errorCaptor.getValue()).contains("第 1 题评分失败").contains("等待 AI 配额超时");
        verify(quotaGate, never()).release(true);
        verify(quotaGate, never()).release(false);
    }
}
