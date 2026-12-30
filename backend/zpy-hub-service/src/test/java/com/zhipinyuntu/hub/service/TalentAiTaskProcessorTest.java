package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.hub.client.TalentHubClient;
import com.zhipinyuntu.hub.client.TalentHubException;
import com.zhipinyuntu.hub.client.UpstreamException;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link TalentAiTaskProcessor} 单测（不依赖真实 Kafka / DB / AI / HTTP）：
 * 覆盖三种任务成功回写 body 精确字段、traceId 补齐、eventId 幂等、JVM 并发锁、503 三次重试退避后 FAILED 回写、
 * 403 单次不重试、缺字段忽略、配额闸获取/释放配对、回写 code!=0 未生效处理、异常全部吞掉不外抛。
 */
@ExtendWith(MockitoExtension.class)
class TalentAiTaskProcessorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());
    private final AiQuotaGate realQuotaGate = new AiQuotaGate(3, 1, 5_000L);

    @Mock
    private HubTaskRepository hubTaskRepository;
    @Mock
    private TalentHubClient talentHubClient;
    @Mock
    private AiQuotaGate mockQuotaGate;

    private TalentAiTaskProcessor processor;

    @BeforeEach
    void setUp() {
        lenient().when(talentHubClient.isCurrentCoachTask(anyLong(),anyString(),anyString())).thenReturn(true);
        processor = new TalentAiTaskProcessor(hubTaskRepository, talentHubClient, realQuotaGate,
                objectMapper, sleeps::add);
    }

    // ==================================================================
    // 1. 三种任务成功链路 + 回写 body 精确字段
    // ==================================================================

    @Test
    void coach_success_postsExactContractBodyAndMarksDone() throws Exception {
        when(hubTaskRepository.insertIfAbsent(eq("TALENT_COACH_EVALUATE"), eq("1001"), eq("evt-c1"),
                anyString(), eq("trace-c1"))).thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(1001L, "tok-coach-1", "trace-c1")).thenReturn(coachInput());
        JsonNode aiResult = coachAiResult();
        when(talentHubClient.coachEvaluate(any(JsonNode.class), eq("trace-c1"))).thenReturn(aiResult);

        processor.handleCoachCompleted(coachEnvelope("evt-c1", "trace-c1", 1001, "tok-coach-1"));

        ArgumentCaptor<String> inputJsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).insertIfAbsent(eq("TALENT_COACH_EVALUATE"), eq("1001"), eq("evt-c1"),
                inputJsonCaptor.capture(), eq("trace-c1"));
        assertThat(inputJsonCaptor.getValue()).contains("\"sessionId\":1001").contains("tok-coach-1");

        ArgumentCaptor<JsonNode> aiBodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).coachEvaluate(aiBodyCaptor.capture(), eq("trace-c1"));
        assertThat(aiBodyCaptor.getValue().path("traceId").asText()).isEqualTo("trace-c1");
        assertThat(aiBodyCaptor.getValue().path("sessionId").asInt()).isEqualTo(1001);

        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postCoachReportResult(eq(1001L), cbCaptor.capture(), eq("trace-c1"));
        JsonNode cb = cbCaptor.getValue();
        assertThat(fieldNames(cb)).containsExactlyInAnyOrder(
                "taskToken", "status", "report", "overallScore", "dimensionScores",
                "guardReport", "promptVersion", "model", "traceId");
        assertThat(cb.path("taskToken").asText()).isEqualTo("tok-coach-1");
        assertThat(cb.path("status").asText()).isEqualTo("DONE");
        assertThat(cb.get("report")).isEqualTo(aiResult);
        assertThat(cb.path("report").path("checkpoints").isArray()).isTrue();
        assertThat(cb.path("overallScore").asDouble()).isEqualTo(78.5d);
        assertThat(cb.get("dimensionScores")).isEqualTo(aiResult.get("dimensionScores"));
        assertThat(cb.get("guardReport")).isEqualTo(aiResult.get("guardReport"));
        assertThat(cb.path("promptVersion").asText()).isEqualTo("AI-CCH-02:v1");
        assertThat(cb.path("model").asText()).isEqualTo("deepseek-chat");
        assertThat(cb.path("traceId").asText()).isEqualTo("trace-c1");

        ArgumentCaptor<String> outCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markDone(eq(11L), outCaptor.capture());
        JsonNode out = objectMapper.readTree(outCaptor.getValue());
        assertThat(out.path("overallScore").asDouble()).isEqualTo(78.5d);
        assertThat(out.has("checkpoints")).isFalse();
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
        assertThat(realQuotaGate.snapshot()).containsEntry("activeTotal", 0);
    }

    @Test
    void coach_inputAlreadyHasTraceId_keepsItForAiButUsesEnvelopeTraceIdInCallback() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        ObjectNode input = coachInput();
        input.put("traceId", "inner-input-trace");
        when(talentHubClient.fetchCoachInput(1001L, "tok-coach-t", "trace-env")).thenReturn(input);
        when(talentHubClient.coachEvaluate(any(JsonNode.class), eq("trace-env"))).thenReturn(coachAiResult());

        processor.handleCoachCompleted(coachEnvelope("evt-c-t", "trace-env", 1001, "tok-coach-t"));

        ArgumentCaptor<JsonNode> aiBodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).coachEvaluate(aiBodyCaptor.capture(), eq("trace-env"));
        assertThat(aiBodyCaptor.getValue().path("traceId").asText()).isEqualTo("inner-input-trace");
        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postCoachReportResult(eq(1001L), cbCaptor.capture(), eq("trace-env"));
        assertThat(cbCaptor.getValue().path("traceId").asText()).isEqualTo("trace-env");
    }

    @Test
    void inventory_success_postsExactContractBodyAndMarksDone() {
        when(hubTaskRepository.insertIfAbsent(eq("TALENT_INVENTORY_INSIGHT"), eq("100"), eq("evt-i1"),
                anyString(), eq("trace-i1"))).thenReturn(Optional.of(12L));
        when(talentHubClient.fetchInventoryInput(100L, "trace-i1")).thenReturn(inventoryInput());
        JsonNode aiResult = inventoryAiResult();
        when(talentHubClient.inventoryInsight(any(JsonNode.class), eq("trace-i1"))).thenReturn(aiResult);

        processor.handleInventoryInsightRequested(
                inventoryEnvelope("evt-i1", "trace-i1", 100, "tok-inv-1", "hash-abc"));

        ArgumentCaptor<JsonNode> aiBodyCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).inventoryInsight(aiBodyCaptor.capture(), eq("trace-i1"));
        assertThat(aiBodyCaptor.getValue().path("traceId").asText()).isEqualTo("trace-i1");
        assertThat(aiBodyCaptor.getValue().path("batchId").asInt()).isEqualTo(100);

        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postInventoryInsightResult(eq(100L), cbCaptor.capture(), eq("trace-i1"));
        JsonNode cb = cbCaptor.getValue();
        assertThat(fieldNames(cb)).containsExactlyInAnyOrder(
                "taskToken", "dataHash", "status", "aiInsight", "guardReport");
        assertThat(cb.path("taskToken").asText()).isEqualTo("tok-inv-1");
        assertThat(cb.path("dataHash").asText()).isEqualTo("hash-abc");
        assertThat(cb.path("status").asText()).isEqualTo("DONE");
        assertThat(cb.get("aiInsight")).isEqualTo(aiResult);
        assertThat(cb.get("guardReport")).isEqualTo(aiResult.get("guardReport"));

        ArgumentCaptor<String> outCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markDone(eq(12L), outCaptor.capture());
        assertThat(outCaptor.getValue()).contains("AI");
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void devPlan_successDraft_postsExactContractBodyAndMarksDone() {
        when(hubTaskRepository.insertIfAbsent(eq("TALENT_DEV_PLAN"), eq("300"), eq("evt-d1"),
                anyString(), eq("trace-d1"))).thenReturn(Optional.of(13L));
        when(talentHubClient.fetchDevPlanInput(300L, "trace-d1")).thenReturn(devInput());
        JsonNode aiResult = devAiResult("DRAFT");
        when(talentHubClient.devPlan(any(JsonNode.class), eq("trace-d1"))).thenReturn(aiResult);

        processor.handleDevPlanRequested(devEnvelope("evt-d1", "trace-d1", 300, "tok-dev-1"));

        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postDevPlanResult(eq(300L), cbCaptor.capture(), eq("trace-d1"));
        JsonNode cb = cbCaptor.getValue();
        assertThat(fieldNames(cb)).containsExactlyInAnyOrder(
                "taskToken", "status", "planResult", "guardReport");
        assertThat(cb.path("taskToken").asText()).isEqualTo("tok-dev-1");
        assertThat(cb.path("status").asText()).isEqualTo("DONE");
        assertThat(cb.get("planResult")).isEqualTo(aiResult);
        assertThat(cb.get("guardReport")).isEqualTo(aiResult.get("guardReport"));

        ArgumentCaptor<String> outCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markDone(eq(13L), outCaptor.capture());
        assertThat(outCaptor.getValue()).contains("\"outcomeType\":\"DRAFT\"");
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void devPlan_needMoreEvidence_stillWritesPlanResultAndOutcomeSummary() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(14L));
        when(talentHubClient.fetchDevPlanInput(301L, "trace-d2")).thenReturn(devInput());
        JsonNode aiResult = devAiResult("NEED_MORE_EVIDENCE");
        when(talentHubClient.devPlan(any(JsonNode.class), eq("trace-d2"))).thenReturn(aiResult);

        processor.handleDevPlanRequested(devEnvelope("evt-d2", "trace-d2", 301, "tok-dev-2"));

        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postDevPlanResult(eq(301L), cbCaptor.capture(), eq("trace-d2"));
        assertThat(cbCaptor.getValue().get("planResult")).isEqualTo(aiResult);
        assertThat(cbCaptor.getValue().get("guardReport")).isEqualTo(aiResult.get("guardReport"));
        ArgumentCaptor<String> outCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markDone(eq(14L), outCaptor.capture());
        assertThat(outCaptor.getValue()).contains("NEED_MORE_EVIDENCE");
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    // ==================================================================
    // 2. 幂等与并发锁
    // ==================================================================

    @Test
    void duplicateEventId_insertIfAbsentEmpty_skipsFetchAiAndCallback() {
        when(hubTaskRepository.insertIfAbsent(eq("TALENT_COACH_EVALUATE"), eq("1001"), eq("evt-dup"),
                anyString(), anyString())).thenReturn(Optional.empty());

        processor.handleCoachCompleted(coachEnvelope("evt-dup", "trace-dup", 1001, "tok-dup"));

        verify(hubTaskRepository, times(1)).insertIfAbsent(eq("TALENT_COACH_EVALUATE"), eq("1001"),
                eq("evt-dup"), anyString(), anyString());
        verifyNoInteractions(talentHubClient);
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void duplicateEventId_inventoryAndDev_alsoSkip() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());

        processor.handleInventoryInsightRequested(inventoryEnvelope("evt-i-dup", "t", 100, "tk", "dh"));
        processor.handleDevPlanRequested(devEnvelope("evt-d-dup", "t", 300, "tk"));

        verify(hubTaskRepository, times(2)).insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(talentHubClient);
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    @Test
    void concurrentSameAttempt_secondDifferentEventSkipped_andLockReleasedAfterFinish() throws Exception {
        when(hubTaskRepository.insertIfAbsent(eq("TALENT_COACH_EVALUATE"), eq("1001"), anyString(),
                anyString(), anyString())).thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());

        CountDownLatch aiEntered = new CountDownLatch(1);
        CountDownLatch releaseAi = new CountDownLatch(1);
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString())).thenAnswer(inv -> {
            aiEntered.countDown();
            releaseAi.await(5, TimeUnit.SECONDS);
            return coachAiResult();
        });

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() ->
                    processor.handleCoachCompleted(coachEnvelope("evt-c1", "trace-1", 1001, "tok-1")));
            assertThat(aiEntered.await(2, TimeUnit.SECONDS)).isTrue();

            // 第二个不同 eventId、同一场次同一任务的消息在第一个 AI 未完成时应立即返回（不阻塞、不执行）
            Future<?> second = executor.submit(() ->
                    processor.handleCoachCompleted(coachEnvelope("evt-c2", "trace-2", 1001, "tok-1")));
            second.get(2, TimeUnit.SECONDS);

            verify(talentHubClient, times(1)).fetchCoachInput(anyLong(), anyString(), anyString());
            verify(talentHubClient, times(1)).coachEvaluate(any(JsonNode.class), anyString());
            verify(hubTaskRepository, times(1)).insertIfAbsent(anyString(), anyString(), anyString(),
                    anyString(), anyString());

            releaseAi.countDown();
            first.get(5, TimeUnit.SECONDS);
            verify(hubTaskRepository, times(1)).markDone(eq(11L), anyString());

            // 第一个完成后锁已释放：同 biz 新 eventId 可以再次正常执行
            when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString())).thenReturn(coachAiResult());
            processor.handleCoachCompleted(coachEnvelope("evt-c3", "trace-3", 1001, "tok-3"));
            verify(hubTaskRepository, times(2)).insertIfAbsent(anyString(), anyString(), anyString(),
                    anyString(), anyString());
            verify(talentHubClient, times(2)).coachEvaluate(any(JsonNode.class), anyString());
            verify(hubTaskRepository, times(2)).markDone(eq(11L), anyString());
        } finally {
            releaseAi.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void lockReleasedAfterFailure_allowsSubsequentNewEventSameBiz() {
        when(hubTaskRepository.insertIfAbsent(eq("TALENT_COACH_EVALUATE"), eq("1001"), anyString(),
                anyString(), anyString())).thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("AI 失败: status=403", false, 403))
                .thenReturn(coachAiResult());

        processor.handleCoachCompleted(coachEnvelope("evt-f1", "trace-1", 1001, "tok-1"));
        processor.handleCoachCompleted(coachEnvelope("evt-f2", "trace-2", 1001, "tok-1"));

        verify(talentHubClient, times(2)).coachEvaluate(any(JsonNode.class), anyString());
        verify(hubTaskRepository, times(1)).markFailed(eq(11L), anyString());
        verify(hubTaskRepository, times(1)).markDone(eq(11L), anyString());
    }

    @Test
    void handle_unknownTaskType_ignored() {
        processor.handle("UNKNOWN_TYPE", "{\"eventId\":\"e1\",\"payload\":{\"sessionId\":1,\"taskToken\":\"t\"}}");
        verifyNoInteractions(hubTaskRepository, talentHubClient);
    }

    // ==================================================================
    // 3. 重试（503 三次、403 一次）与 FAILED 回写
    // ==================================================================

    @Test
    void coach_ai503ThreeTimes_sendsFailedCallbackOnceAndMarksFailed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("AI 对练报告评估失败: status=503", true, 503));

        processor.handleCoachCompleted(coachEnvelope("evt-503", "trace-503", 1001, "tok-503"));

        verify(talentHubClient, times(3)).coachEvaluate(any(JsonNode.class), anyString());
        assertThat(sleeps).containsExactly(2000L, 4000L);

        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient, times(1)).postCoachReportResult(eq(1001L), cbCaptor.capture(), eq("trace-503"));
        JsonNode cb = cbCaptor.getValue();
        assertThat(fieldNames(cb)).containsExactlyInAnyOrder("taskToken", "status", "errorMessage");
        assertThat(cb.path("taskToken").asText()).isEqualTo("tok-503");
        assertThat(cb.path("status").asText()).isEqualTo("FAILED");
        assertThat(cb.path("errorMessage").asText()).contains("503").hasSizeLessThanOrEqualTo(300);
        verify(hubTaskRepository).markFailed(eq(11L), contains("503"));
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void coach_ai403NonRetryable_calledOnceWithoutSleepAndSendsFailedCallback() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("AI 对练报告评估失败: status=403 bad token", false, 403));

        processor.handleCoachCompleted(coachEnvelope("evt-403", "trace-403", 1001, "tok-403"));

        verify(talentHubClient, times(1)).coachEvaluate(any(JsonNode.class), anyString());
        assertThat(sleeps).isEmpty();
        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient, times(1)).postCoachReportResult(eq(1001L), cbCaptor.capture(), eq("trace-403"));
        assertThat(cbCaptor.getValue().path("status").asText()).isEqualTo("FAILED");
        assertThat(cbCaptor.getValue().path("taskToken").asText()).isEqualTo("tok-403");
        verify(hubTaskRepository).markFailed(eq(11L), contains("403"));
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void coach_plainUpstreamExceptionWith403Message_notRetried() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenThrow(new UpstreamException("AI 对练评估失败: status=403 Token 配错"));

        processor.handleCoachCompleted(coachEnvelope("evt-403u", "trace-403u", 1001, "tok-403u"));

        verify(talentHubClient, times(1)).coachEvaluate(any(JsonNode.class), anyString());
        assertThat(sleeps).isEmpty();
        verify(talentHubClient, times(1)).postCoachReportResult(eq(1001L), any(JsonNode.class), eq("trace-403u"));
        verify(hubTaskRepository).markFailed(eq(11L), anyString());
    }

    @Test
    void inventory_ai503OnceThenSuccess_retriesWith2sBackoffAndSucceeds() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(12L));
        when(talentHubClient.fetchInventoryInput(eq(100L), anyString())).thenReturn(inventoryInput());
        when(talentHubClient.inventoryInsight(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("AI 盘点洞察失败: status=503", true, 503))
                .thenReturn(inventoryAiResult());

        processor.handleInventoryInsightRequested(inventoryEnvelope("evt-i-retry", "trace-ir", 100, "tok-ir", "hash-9"));

        verify(talentHubClient, times(2)).inventoryInsight(any(JsonNode.class), anyString());
        assertThat(sleeps).containsExactly(2000L);
        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postInventoryInsightResult(eq(100L), cbCaptor.capture(), eq("trace-ir"));
        assertThat(cbCaptor.getValue().path("status").asText()).isEqualTo("DONE");
        assertThat(cbCaptor.getValue().path("dataHash").asText()).isEqualTo("hash-9");
        verify(hubTaskRepository).markDone(eq(12L), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    @Test
    void inventory_ai503ThreeTimes_sendsFailedBodyWithDataHash() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(12L));
        when(talentHubClient.fetchInventoryInput(eq(100L), anyString())).thenReturn(inventoryInput());
        when(talentHubClient.inventoryInsight(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("AI 盘点洞察失败: status=503", true, 503));

        processor.handleInventoryInsightRequested(
                inventoryEnvelope("evt-i-fail", "trace-if", 100, "tok-if", "hash-fail-1"));

        verify(talentHubClient, times(3)).inventoryInsight(any(JsonNode.class), anyString());
        assertThat(sleeps).containsExactly(2000L, 4000L);
        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient, times(1)).postInventoryInsightResult(eq(100L), cbCaptor.capture(), eq("trace-if"));
        JsonNode cb = cbCaptor.getValue();
        assertThat(fieldNames(cb)).containsExactlyInAnyOrder(
                "taskToken", "dataHash", "status", "errorMessage");
        assertThat(cb.path("dataHash").asText()).isEqualTo("hash-fail-1");
        assertThat(cb.path("status").asText()).isEqualTo("FAILED");
        verify(hubTaskRepository).markFailed(eq(12L), anyString());
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void dev_ai500ThreeTimes_sendsFailedBodyWithoutDataHashAndMarksFailed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(13L));
        when(talentHubClient.fetchDevPlanInput(eq(300L), anyString())).thenReturn(devInput());
        when(talentHubClient.devPlan(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("AI 发展建议失败: status=500", true, 500));

        processor.handleDevPlanRequested(devEnvelope("evt-d-fail", "trace-df", 300, "tok-df"));

        verify(talentHubClient, times(3)).devPlan(any(JsonNode.class), anyString());
        assertThat(sleeps).containsExactly(2000L, 4000L);
        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient, times(1)).postDevPlanResult(eq(300L), cbCaptor.capture(), eq("trace-df"));
        JsonNode cb = cbCaptor.getValue();
        assertThat(fieldNames(cb)).containsExactlyInAnyOrder("taskToken", "status", "errorMessage");
        assertThat(cb.path("taskToken").asText()).isEqualTo("tok-df");
        assertThat(cb.path("status").asText()).isEqualTo("FAILED");
        verify(hubTaskRepository).markFailed(eq(13L), anyString());
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void failureCallback_errorMessageTruncatedTo300Chars() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        String longMsg = "上游模型超时详情:" + "x".repeat(600);
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException(longMsg, false, 502));

        processor.handleCoachCompleted(coachEnvelope("evt-long", "trace-long", 1001, "tok-long"));

        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postCoachReportResult(eq(1001L), cbCaptor.capture(), eq("trace-long"));
        assertThat(cbCaptor.getValue().path("errorMessage").asText()).hasSize(300);
        ArgumentCaptor<String> errCaptor = ArgumentCaptor.forClass(String.class);
        verify(hubTaskRepository).markFailed(eq(11L), errCaptor.capture());
        assertThat(errCaptor.getValue()).hasSizeLessThanOrEqualTo(2000);
    }

    @Test
    void failureCallbackThrows_exceptionSwallowedAndStillMarksHubFailed() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("status=403", false, 403));
        doThrow(new RuntimeException("callback network down")).when(talentHubClient)
                .postCoachReportResult(eq(1001L), any(JsonNode.class), anyString());

        assertThatCode(() -> processor.handleCoachCompleted(
                coachEnvelope("evt-cbf", "trace-cbf", 1001, "tok-cbf"))).doesNotThrowAnyException();

        verify(hubTaskRepository).markFailed(eq(11L), anyString());
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void aiReturnsNonObjectResult_treatedAsFailureAndSendsFailedCallback() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenReturn(objectMapper.createArrayNode().add("bad"));

        processor.handleCoachCompleted(coachEnvelope("evt-arr", "trace-arr", 1001, "tok-arr"));

        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postCoachReportResult(eq(1001L), cbCaptor.capture(), eq("trace-arr"));
        assertThat(cbCaptor.getValue().path("status").asText()).isEqualTo("FAILED");
        verify(hubTaskRepository).markFailed(eq(11L), anyString());
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    // ==================================================================
    // 4. 缺字段 / 非法信封忽略（不写库、不调 HTTP）
    // ==================================================================

    @Test
    void invalidEnvelopes_areIgnored() {
        processor.handleCoachCompleted(null);
        processor.handleCoachCompleted("   ");
        processor.handleCoachCompleted("not-json");
        processor.handleCoachCompleted("[1,2,3]");
        processor.handleCoachCompleted("{\"payload\":{\"sessionId\":1001,\"taskToken\":\"t\"}}");
        processor.handleCoachCompleted("{\"eventId\":\" \",\"payload\":{\"sessionId\":1001,\"taskToken\":\"t\"}}");
        processor.handleCoachCompleted("{\"eventId\":\"e1\"}");
        processor.handleCoachCompleted("{\"eventId\":\"e1\",\"payload\":null}");
        processor.handleCoachCompleted("{\"eventId\":\"e1\",\"payload\":[]}");

        verifyNoInteractions(hubTaskRepository, talentHubClient);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void missingCoachRequiredFields_areIgnored() {
        processor.handleCoachCompleted(rawCoachPayload("{}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"taskToken\":\"t\"}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"sessionId\":null,\"taskToken\":\"t\"}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"sessionId\":0,\"taskToken\":\"t\"}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"sessionId\":-3,\"taskToken\":\"t\"}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"sessionId\":\"abc\",\"taskToken\":\"t\"}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"sessionId\":1001}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"sessionId\":1001,\"taskToken\":\"  \"}"));
        processor.handleCoachCompleted(rawCoachPayload("{\"sessionId\":1001,\"taskToken\":null}"));

        verifyNoInteractions(hubTaskRepository, talentHubClient);
    }

    @Test
    void missingInventoryRequiredFields_areIgnored() {
        processor.handleInventoryInsightRequested(rawInventoryPayload("{\"taskToken\":\"t\"}"));
        processor.handleInventoryInsightRequested(rawInventoryPayload("{\"batchId\":0,\"taskToken\":\"t\"}"));
        processor.handleInventoryInsightRequested(rawInventoryPayload("{\"batchId\":100}"));
        processor.handleInventoryInsightRequested(rawInventoryPayload("{\"batchId\":100,\"taskToken\":\"\"}"));

        verifyNoInteractions(hubTaskRepository, talentHubClient);
    }

    @Test
    void missingDevRequiredFields_areIgnored() {
        processor.handleDevPlanRequested(rawDevPayload("{\"taskToken\":\"t\"}"));
        processor.handleDevPlanRequested(rawDevPayload("{\"planId\":null,\"taskToken\":\"t\"}"));
        processor.handleDevPlanRequested(rawDevPayload("{\"planId\":300}"));
        processor.handleDevPlanRequested(rawDevPayload("{\"planId\":300,\"taskToken\":\" \"}"));

        verifyNoInteractions(hubTaskRepository, talentHubClient);
    }

    // ==================================================================
    // 5. 拉输入失败、回写未生效、迟到回写幂等忽略
    // ==================================================================

    @Test
    void fetchInputFailure_sendsFailedCallbackWithoutCallingAi() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString()))
                .thenThrow(new TalentHubException("talent-service 拉取输入快照 Result.code 非 0: code=40010", false, 200));

        processor.handleCoachCompleted(coachEnvelope("evt-gf", "trace-gf", 1001, "tok-gf"));

        verify(talentHubClient, never()).coachEvaluate(any(JsonNode.class), anyString());
        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postCoachReportResult(eq(1001L), cbCaptor.capture(), eq("trace-gf"));
        assertThat(cbCaptor.getValue().path("status").asText()).isEqualTo("FAILED");
        assertThat(cbCaptor.getValue().path("errorMessage").asText()).contains("40010");
        verify(hubTaskRepository).markFailed(eq(11L), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void fetchInputReturnsNull_treatedAsFailure() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(12L));
        when(talentHubClient.fetchInventoryInput(eq(100L), anyString())).thenReturn(null);

        processor.handleInventoryInsightRequested(inventoryEnvelope("evt-null-in", "trace-ni", 100, "tok-ni", "dh-1"));

        verify(talentHubClient, never()).inventoryInsight(any(JsonNode.class), anyString());
        ArgumentCaptor<JsonNode> cbCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(talentHubClient).postInventoryInsightResult(eq(100L), cbCaptor.capture(), eq("trace-ni"));
        assertThat(cbCaptor.getValue().path("status").asText()).isEqualTo("FAILED");
        assertThat(cbCaptor.getValue().path("dataHash").asText()).isEqualTo("dh-1");
        verify(hubTaskRepository).markFailed(eq(12L), anyString());
    }

    @Test
    void doneCallbackCodeNonZeroRejected_marksHubFailedWithoutCallbackStorm() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(12L));
        when(talentHubClient.fetchInventoryInput(eq(100L), anyString())).thenReturn(inventoryInput());
        when(talentHubClient.inventoryInsight(any(JsonNode.class), anyString())).thenReturn(inventoryAiResult());
        doThrow(new TalentHubException("盘点洞察结果回写 回写未生效: code=40020", false, 200))
                .when(talentHubClient).postInventoryInsightResult(eq(100L), any(JsonNode.class), anyString());

        processor.handleInventoryInsightRequested(inventoryEnvelope("evt-late", "trace-late", 100, "tok-late", "dh-2"));

        verify(talentHubClient, times(1)).postInventoryInsightResult(eq(100L), any(JsonNode.class), anyString());
        verify(hubTaskRepository).markFailed(eq(12L), contains("回写未生效"));
        verify(hubTaskRepository, never()).markDone(anyLong(), anyString());
    }

    @Test
    void lateWriteIgnoredIdempotentlyByDownstreamWithOkCode_marksHubDone() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(13L));
        when(talentHubClient.fetchDevPlanInput(eq(300L), anyString())).thenReturn(devInput());
        when(talentHubClient.devPlan(any(JsonNode.class), anyString())).thenReturn(devAiResult("DRAFT"));
        // 下游幂等忽略迟到回写时仍返回 code=0（void 正常返回不抛异常）
        org.mockito.Mockito.doNothing().when(talentHubClient)
                .postDevPlanResult(eq(300L), any(JsonNode.class), anyString());

        processor.handleDevPlanRequested(devEnvelope("evt-ok-late", "trace-ol", 300, "tok-ol"));

        verify(talentHubClient, times(1)).postDevPlanResult(eq(300L), any(JsonNode.class), eq("trace-ol"));
        verify(hubTaskRepository).markDone(eq(13L), anyString());
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    @Test
    void markDoneDbFailureAfterSuccessfulCallback_doesNotSendFailedCallback() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(11L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString())).thenReturn(coachAiResult());
        when(hubTaskRepository.markDone(eq(11L), anyString())).thenThrow(new RuntimeException("db write fail"));

        assertThatCode(() -> processor.handleCoachCompleted(
                coachEnvelope("evt-md", "trace-md", 1001, "tok-md"))).doesNotThrowAnyException();

        verify(talentHubClient, times(1)).postCoachReportResult(eq(1001L), any(JsonNode.class), eq("trace-md"));
        verify(hubTaskRepository, never()).markFailed(anyLong(), anyString());
    }

    // ==================================================================
    // 6. AiQuotaGate 配额闸（Mock 配额闸验证签名与配对）
    // ==================================================================

    @Test
    void quotaGate_highPriorityForCoach_lowPriorityForInventoryAndDev_releasedInPairs() {
        when(mockQuotaGate.acquireTimeoutMs()).thenReturn(120L);
        when(mockQuotaGate.acquire(anyBoolean(), eq(120L))).thenReturn(true);
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(21L));
        when(talentHubClient.fetchCoachInput(anyLong(), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.fetchInventoryInput(anyLong(), anyString())).thenReturn(inventoryInput());
        when(talentHubClient.fetchDevPlanInput(anyLong(), anyString())).thenReturn(devInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString())).thenReturn(coachAiResult());
        when(talentHubClient.inventoryInsight(any(JsonNode.class), anyString())).thenReturn(inventoryAiResult());
        when(talentHubClient.devPlan(any(JsonNode.class), anyString())).thenReturn(devAiResult("DRAFT"));
        TalentAiTaskProcessor p = new TalentAiTaskProcessor(hubTaskRepository, talentHubClient, mockQuotaGate,
                objectMapper, sleeps::add);

        p.handleCoachCompleted(coachEnvelope("evt-q1", "t1", 1001, "tk1"));
        p.handleInventoryInsightRequested(inventoryEnvelope("evt-q2", "t2", 100, "tk2", "dh2"));
        p.handleDevPlanRequested(devEnvelope("evt-q3", "t3", 300, "tk3"));

        verify(mockQuotaGate, times(1)).acquire(true, 120L);
        verify(mockQuotaGate, times(1)).release(true);
        verify(mockQuotaGate, times(2)).acquire(false, 120L);
        verify(mockQuotaGate, times(2)).release(false);
        verify(talentHubClient, times(1)).coachEvaluate(any(JsonNode.class), anyString());
        verify(talentHubClient, times(1)).inventoryInsight(any(JsonNode.class), anyString());
        verify(talentHubClient, times(1)).devPlan(any(JsonNode.class), anyString());
    }

    @Test
    void quotaGateAcquireTimeout_retriedUpTo3TimesWithoutReleasingOrCallingAi() {
        when(mockQuotaGate.acquireTimeoutMs()).thenReturn(50L);
        when(mockQuotaGate.acquire(true, 50L)).thenReturn(false);
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(22L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        TalentAiTaskProcessor p = new TalentAiTaskProcessor(hubTaskRepository, talentHubClient, mockQuotaGate,
                objectMapper, sleeps::add);

        p.handleCoachCompleted(coachEnvelope("evt-qto", "t-qto", 1001, "tk-qto"));

        verify(mockQuotaGate, times(3)).acquire(true, 50L);
        verify(mockQuotaGate, never()).release(anyBoolean());
        verify(talentHubClient, never()).coachEvaluate(any(JsonNode.class), anyString());
        assertThat(sleeps).containsExactly(2000L, 4000L);
        verify(talentHubClient).postCoachReportResult(eq(1001L), any(JsonNode.class), eq("t-qto"));
        verify(hubTaskRepository).markFailed(eq(22L), contains("配额"));
    }

    @Test
    void ai403WithMockedQuotaGate_releasesAcquiredPermitOnlyOnce() {
        lenient().when(mockQuotaGate.acquireTimeoutMs()).thenReturn(80L);
        when(mockQuotaGate.acquire(true, 80L)).thenReturn(true);
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(23L));
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("status=403", false, 403));
        TalentAiTaskProcessor p = new TalentAiTaskProcessor(hubTaskRepository, talentHubClient, mockQuotaGate,
                objectMapper, sleeps::add);

        p.handleCoachCompleted(coachEnvelope("evt-q403", "t-q403", 1001, "tk-q403"));

        verify(mockQuotaGate, times(1)).acquire(true, 80L);
        verify(mockQuotaGate, times(1)).release(true);
        verify(talentHubClient, times(1)).coachEvaluate(any(JsonNode.class), anyString());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void repositoryInsertThrows_swallowedAndDoesNotLeakLock() {
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"))
                .thenReturn(Optional.of(31L));

        assertThatCode(() -> processor.handleCoachCompleted(
                coachEnvelope("evt-db1", "t-db1", 1001, "tk-db"))).doesNotThrowAnyException();
        verifyNoInteractions(talentHubClient);

        // 第二次同 biz 新 eventId 不被残留锁阻塞
        when(talentHubClient.fetchCoachInput(eq(1001L), anyString(), anyString())).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(JsonNode.class), anyString())).thenReturn(coachAiResult());
        processor.handleCoachCompleted(coachEnvelope("evt-db2", "t-db2", 1001, "tk-db"));
        verify(hubTaskRepository).markDone(eq(31L), anyString());
    }

    // ==================================================================
    // 辅助构造
    // ==================================================================

    @Test
    void mockedSleeper_verifiedBackoffDelays2sAnd4sOnRetryableFailures() throws Exception {
        Sleeper mockedSleeper = mock(Sleeper.class);
        TalentAiTaskProcessor p = new TalentAiTaskProcessor(hubTaskRepository, talentHubClient, realQuotaGate,
                objectMapper, mockedSleeper);
        when(hubTaskRepository.insertIfAbsent(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(41L));
        when(talentHubClient.fetchDevPlanInput(eq(300L), anyString())).thenReturn(devInput());
        when(talentHubClient.devPlan(any(JsonNode.class), anyString()))
                .thenThrow(new TalentHubException("AI 发展建议失败: status=502", true, 502));

        p.handleDevPlanRequested(devEnvelope("evt-sl", "t-sl", 300, "tk-sl"));

        verify(talentHubClient, times(3)).devPlan(any(JsonNode.class), anyString());
        verify(mockedSleeper, times(1)).sleep(2000L);
        verify(mockedSleeper, times(1)).sleep(4000L);
        verify(mockedSleeper, times(2)).sleep(anyLong());
        verify(hubTaskRepository).markFailed(eq(41L), anyString());
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private ObjectNode coachInput() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("sessionId", 1001L);
        node.put("kbPackageId", 12L);
        node.putArray("turns").addObject().put("turnNo", 1).put("candidateText", "我负责尽调");
        return node;
    }

    private ObjectNode inventoryInput() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("batchId", 100L);
        node.put("dataHash", "hash-abc");
        node.putObject("factsSnapshot").putArray("factCatalog");
        return node;
    }

    private ObjectNode devInput() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("planId", 300L);
        node.put("employeeRef", "GJ0003");
        return node;
    }

    private ObjectNode coachAiResult() {
        try {
            return (ObjectNode) objectMapper.readTree("""
                    {"overallScore":78.5,
                     "dimensionScores":[{"dimensionCode":"COVERAGE","dimensionName":"覆盖","weight":25,"rawScore":80.0,"adjustedScore":80.0}],
                     "checkpoints":[{"checkpointCode":"CP_1","coverageStatus":"PROBED","anchorLevel":4}],
                     "missedCheckpoints":[],"strengths":["结构清晰"],"improvementSuggestions":[],
                     "attractionFeedback":{"summary":"回答完整","answeredConcerns":[],"unansweredConcerns":[]},
                     "summary":"整体表现稳健",
                     "guardReport":{"totalItems":1,"droppedItems":0,"retryCount":0,"warnings":[],"visitedNodes":["compute_scores"]},
                     "model":"deepseek-chat","promptVersion":"AI-CCH-02:v1"}
                    """);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private ObjectNode inventoryAiResult() {
        try {
            return (ObjectNode) objectMapper.readTree("""
                    {"factsSummary":"高潜占比为 30.0%","summarySource":"AI",
                     "analysisClues":[{"title":"后备充足","detail":"...","inferenceBasis":"...","factRefs":["f_high_potential_pct"]}],
                     "pendingVerification":[{"pendingItemId":"issue_1","questionToVerify":"是否已核实？"}],
                     "guardReport":{"droppedClues":0,"retried":0,"warnings":[],"visitedNodes":["verify_snapshot"]},
                     "model":"deepseek-chat","promptVersion":"AI-INV-01:v1"}
                    """);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private ObjectNode devAiResult(String outcomeType) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("outcomeType", outcomeType);
        node.putArray("stages").addObject().put("stage", "SHORT_TERM").putArray("actions");
        node.putArray("missingEvidence");
        node.putArray("discussionGuide").addObject().put("question", "希望补充哪段项目？").put("purpose", "补充证据");
        node.putObject("guardReport").put("totalItems", 1).put("droppedItems", 0);
        node.put("model", "deepseek-chat");
        node.put("promptVersion", "AI-DVP-01:v1");
        return node;
    }

    private String coachEnvelope(String eventId, String traceId, long sessionId, String taskToken) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("eventId", eventId);
        root.put("eventType", "talent.coach.completed");
        root.put("traceId", traceId);
        ObjectNode payload = root.putObject("payload");
        payload.put("sessionId", sessionId);
        payload.put("taskToken", taskToken);
        return root.toString();
    }

    private String inventoryEnvelope(String eventId, String traceId, long batchId, String taskToken, String dataHash) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("eventId", eventId);
        root.put("eventType", "talent.insight.requested");
        root.put("traceId", traceId);
        ObjectNode payload = root.putObject("payload");
        payload.put("batchId", batchId);
        payload.put("taskToken", taskToken);
        payload.put("dataHash", dataHash);
        return root.toString();
    }

    private String devEnvelope(String eventId, String traceId, long planId, String taskToken) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("eventId", eventId);
        root.put("eventType", "talent.devplan.requested");
        root.put("traceId", traceId);
        ObjectNode payload = root.putObject("payload");
        payload.put("planId", planId);
        payload.put("taskToken", taskToken);
        return root.toString();
    }

    private String rawCoachPayload(String payloadJson) {
        return "{\"eventId\":\"bad-c\",\"eventType\":\"talent.coach.completed\",\"traceId\":\"tb\",\"payload\":"
                + payloadJson + "}";
    }

    private String rawInventoryPayload(String payloadJson) {
        return "{\"eventId\":\"bad-i\",\"eventType\":\"talent.insight.requested\",\"traceId\":\"tb\",\"payload\":"
                + payloadJson + "}";
    }

    private String rawDevPayload(String payloadJson) {
        return "{\"eventId\":\"bad-d\",\"eventType\":\"talent.devplan.requested\",\"traceId\":\"tb\",\"payload\":"
                + payloadJson + "}";
    }

    @Test
    void delayedCoachTaskSkipsQuotaModelAndCallback() {
        var worker = new TalentAiTaskProcessor(hubTaskRepository,talentHubClient,mockQuotaGate,objectMapper,sleeps::add);
        when(hubTaskRepository.insertIfAbsent(anyString(),anyString(),anyString(),anyString(),anyString()))
                .thenReturn(Optional.of(101L));
        when(talentHubClient.fetchCoachInput(1001L,"old","delayed"))
                .thenReturn(objectMapper.createObjectNode().put("applied",false).put("reason","STALE_OR_STATUS_MISMATCH"));
        worker.handleCoachCompleted(coachEnvelope("evt-late","delayed",1001,"old"));
        verifyNoInteractions(mockQuotaGate);
        verify(talentHubClient,never()).coachEvaluate(any(),anyString());
        verify(talentHubClient,never()).postCoachReportResult(anyLong(),any(),anyString());
        verify(hubTaskRepository).markFailed(eq(101L),contains("失效"));
    }

    @Test
    void supersededDuringBackoffDoesNotStartAnotherEvaluation() {
        when(hubTaskRepository.insertIfAbsent(anyString(),anyString(),anyString(),anyString(),anyString()))
                .thenReturn(Optional.of(102L));
        when(talentHubClient.fetchCoachInput(1001L,"old","backoff"))
                .thenReturn(coachInput(),objectMapper.createObjectNode().put("applied",false));
        when(talentHubClient.coachEvaluate(any(),eq("backoff")))
                .thenThrow(new TalentHubException("synthetic",true,503));
        processor.handleCoachCompleted(coachEnvelope("evt-retry","backoff",1001,"old"));
        verify(talentHubClient,times(2)).fetchCoachInput(1001L,"old","backoff");
        verify(talentHubClient,times(1)).coachEvaluate(any(),eq("backoff"));
        verify(talentHubClient,never()).postCoachReportResult(anyLong(),any(),anyString());
        verify(hubTaskRepository).markFailed(eq(102L),contains("失效"));
    }

    @Test
    void replacementIsNotDroppedWhileOldInputIsStillInFlight() throws Exception {
        var waiting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(hubTaskRepository.insertIfAbsent(anyString(),anyString(),anyString(),anyString(),anyString()))
                .thenReturn(Optional.of(103L),Optional.of(104L));
        when(talentHubClient.fetchCoachInput(1001L,"old","late")).thenAnswer(call -> {
            waiting.countDown();
            release.await(5,TimeUnit.SECONDS);
            return objectMapper.createObjectNode().put("applied",false);
        });
        when(talentHubClient.fetchCoachInput(1001L,"new","retry")).thenReturn(coachInput());
        when(talentHubClient.coachEvaluate(any(),eq("retry"))).thenReturn(coachAiResult());
        var pool = Executors.newSingleThreadExecutor();
        try {
            var old=pool.submit(()->processor.handleCoachCompleted(coachEnvelope("evt-old","late",1001,"old")));
            assertThat(waiting.await(3,TimeUnit.SECONDS)).isTrue();
            processor.handleCoachCompleted(coachEnvelope("evt-new","retry",1001,"new"));
            verify(hubTaskRepository).markDone(eq(104L),anyString());
            release.countDown();
            old.get(5,TimeUnit.SECONDS);
            verify(hubTaskRepository).markFailed(eq(103L),contains("失效"));
            verify(talentHubClient,times(1)).coachEvaluate(any(),anyString());
            verify(talentHubClient,times(1)).postCoachReportResult(anyLong(),any(),anyString());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void taskSupersededDuringQuotaWaitReleasesPermitAndSkipsModelAndCallback() throws Exception {
        var worker = new TalentAiTaskProcessor(hubTaskRepository,talentHubClient,mockQuotaGate,objectMapper,sleeps::add);
        var queued = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var active = new java.util.concurrent.atomic.AtomicReference<>("a");
        when(hubTaskRepository.insertIfAbsent(anyString(),anyString(),anyString(),anyString(),anyString()))
                .thenReturn(Optional.of(105L),Optional.of(106L));
        when(talentHubClient.fetchCoachInput(eq(1001L),anyString(),anyString())).thenReturn(coachInput());
        lenient().when(talentHubClient.isCurrentCoachTask(eq(1001L),anyString(),anyString()))
                .thenAnswer(call->active.get().equals(call.getArgument(1)));
        when(mockQuotaGate.acquireTimeoutMs()).thenReturn(5000L);
        when(mockQuotaGate.acquire(true,5000L)).thenAnswer(call->{
            if (queued.getCount()==0) return true;
            queued.countDown();
            return resume.await(5,TimeUnit.SECONDS);
        });
        when(talentHubClient.coachEvaluate(any(),anyString())).thenReturn(coachAiResult());
        var pool = Executors.newSingleThreadExecutor();
        try {
            var old=pool.submit(()->worker.handleCoachCompleted(coachEnvelope("evt-A","late",1001,"a")));
            assertThat(queued.await(3,TimeUnit.SECONDS)).isTrue();
            active.set("b");
            worker.handleCoachCompleted(coachEnvelope("evt-B","retry",1001,"b"));
            resume.countDown();
            old.get(5,TimeUnit.SECONDS);
            verify(mockQuotaGate,times(2)).release(true);
            verify(talentHubClient,never()).coachEvaluate(any(),eq("late"));
            verify(talentHubClient,never()).postCoachReportResult(anyLong(),any(),eq("late"));
            verify(talentHubClient).coachEvaluate(any(),eq("retry"));
            verify(talentHubClient).postCoachReportResult(eq(1001L),any(),eq("retry"));
            verify(hubTaskRepository).markFailed(eq(105L),contains("失效"));
            verify(hubTaskRepository).markDone(eq(106L),anyString());
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }
}
