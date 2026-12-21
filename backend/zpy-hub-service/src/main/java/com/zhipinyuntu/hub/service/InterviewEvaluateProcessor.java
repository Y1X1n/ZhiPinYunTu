package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.hub.client.AiInterviewClient;
import com.zhipinyuntu.hub.client.ApplicationClient;
import com.zhipinyuntu.hub.client.UpstreamException;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * AI 面试完成事件处理（M2_CONTRACTS §2，task_type=INTERVIEW_EVALUATE）：
 *
 * <ol>
 *   <li>解析信封 {@code {eventId, payload:{inviteId, applicationId, job:{title}, resume, items:[{index, question,
 *       dimension, answer, followupQuestion?, followupAnswer?}]}}}；幂等插入
 *       {@code hub_tasks(task_type='INTERVIEW_EVALUATE', biz_id=inviteId, event_id=eventId, status='RUNNING',
 *       input=payloadJson)} ON CONFLICT (event_id) DO NOTHING，已存在（重复消费）直接返回；</li>
 *   <li>对 items 逐题调 AI {@code POST /api/ai/interview/score}（每题超时 60s，失败重试 1 次）→ 组装
 *       {@code itemScores[i] = {index, dimension, score, comment, coveredPoints}}；</li>
 *   <li>汇总调 AI {@code POST /api/ai/interview/report}（body {@code {jobTitle, candidateName?, items:[{index,
 *       question, dimension, answer, followupQuestion?, followupAnswer?, score:{dimension, score, comment}}]}}，
 *       失败重试 2 次，间隔 1s / 2s）；</li>
 *   <li>成功：调 application-service 内部 {@code POST /api/application/internal/interview-invites/{inviteId}/report
 *       {report, itemScores}}，更新 hub_task {@code status=DONE, output={overallScore}}；</li>
 *   <li>任意终失败：更新 hub_task {@code status=FAILED, error_msg}，记日志；<b>不调用 report 接口</b>
 *       （报告保持未就绪，HR 侧显示评估中）；异常不外抛。</li>
 * </ol>
 *
 * @author zhipinyuntu
 */
@Service
public class InterviewEvaluateProcessor {

    private static final Logger log = LoggerFactory.getLogger(InterviewEvaluateProcessor.class);

    /** 任务类型（hub_tasks.task_type）。 */
    public static final String TASK_TYPE = HubTaskRepository.TASK_TYPE_INTERVIEW_EVALUATE;
    /** 报告生成最大尝试次数：首次 + 重试 2 次。 */
    public static final int REPORT_MAX_ATTEMPTS = 3;
    /** 报告重试间隔（毫秒）：第 1 次失败后 1s，第 2 次失败后 2s。 */
    static final long[] REPORT_RETRY_DELAYS_MS = {1000L, 2000L};
    /** 单题评分最大尝试次数：首次 + 重试 1 次。 */
    public static final int ITEM_MAX_ATTEMPTS = 2;
    /** 单题评分重试间隔（毫秒）。 */
    static final long ITEM_RETRY_DELAY_MS = 1000L;

    private final HubTaskRepository hubTaskRepository;
    private final ApplicationClient applicationClient;
    private final AiInterviewClient aiInterviewClient;
    private final ObjectMapper objectMapper;
    private final Sleeper sleeper;
    private final AiQuotaGate aiQuotaGate;

    public InterviewEvaluateProcessor(HubTaskRepository hubTaskRepository,
                                      ApplicationClient applicationClient,
                                      AiInterviewClient aiInterviewClient,
                                      ObjectMapper objectMapper,
                                      Sleeper sleeper,
                                      AiQuotaGate aiQuotaGate) {
        this.hubTaskRepository = hubTaskRepository;
        this.applicationClient = applicationClient;
        this.aiInterviewClient = aiInterviewClient;
        this.objectMapper = objectMapper;
        this.sleeper = sleeper;
        this.aiQuotaGate = aiQuotaGate;
    }

    /**
     * 处理一条 Kafka 消息（UTF-8 JSON 信封）。所有异常在方法内消化并记日志，不向外抛出。
     */
    public void handle(String message) {
        if (message == null || message.isBlank()) {
            log.warn("忽略空面试完成事件消息");
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(message);
        } catch (Exception ex) {
            log.warn("忽略无法解析的面试完成事件消息: {}", abbreviate(message, 200));
            return;
        }
        if (root == null || !root.isObject()) {
            log.warn("忽略非对象面试完成事件消息: {}", abbreviate(message, 200));
            return;
        }
        String eventId = text(root, "eventId");
        if (eventId == null) {
            log.warn("忽略缺少 eventId 的面试完成事件消息");
            return;
        }
        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            log.warn("忽略缺少 payload 的面试完成事件 eventId={}", eventId);
            return;
        }
        String inviteId = asIdText(payload.get("inviteId"));
        if (inviteId == null) {
            log.warn("忽略缺少 inviteId 的面试完成事件 eventId={}", eventId);
            return;
        }
        String eventType = text(root, "eventType");
        String traceId = sanitizeTraceId(text(root, "traceId"));
        TraceContext.put(traceId);
        try {
            log.info("收到面试完成事件 inviteId={} eventId={} eventType={} traceId={}",
                    inviteId, eventId, eventType, traceId);
            String payloadJson;
            try {
                payloadJson = objectMapper.writeValueAsString(payload);
            } catch (JsonProcessingException ex) {
                payloadJson = payload.toString();
            }
            Optional<Long> taskId = hubTaskRepository.insertIfAbsent(TASK_TYPE, inviteId, eventId, payloadJson,
                    traceId);
            if (taskId.isEmpty()) {
                log.info("面试完成事件重复（eventId 已处理），跳过 inviteId={} eventId={} traceId={}",
                        inviteId, eventId, traceId);
                return;
            }
            process(taskId.get(), inviteId, payload, eventId, traceId);
        } catch (Exception ex) {
            // 不向外抛异常：避免 Kafka 容器无限重投（终失败已记录 hub_task / 日志）
            log.error("处理面试完成事件异常（已忽略，不重投） inviteId={} eventId={} traceId={}",
                    inviteId, eventId, traceId, ex);
        } finally {
            TraceContext.clear();
        }
    }

    private void process(long taskId, String inviteId, JsonNode payload, String eventId, String traceId) {
        // 校验基础载荷（不合法不重试，直接终失败）
        JsonNode rawItems = payload.get("items");
        if (rawItems == null || !rawItems.isArray() || rawItems.isEmpty()) {
            recordFailure(taskId, inviteId, eventId, "事件缺少 items 逐题问答", traceId);
            return;
        }
        JsonNode job = payload.get("job");
        String jobTitle = job != null && job.isObject() ? text(job, "title") : null;
        if (jobTitle == null) {
            recordFailure(taskId, inviteId, eventId, "事件缺少 job.title", traceId);
            return;
        }
        String candidateName = null;
        JsonNode resume = payload.get("resume");
        if (resume != null && resume.isObject()) {
            JsonNode basic = resume.get("basic");
            if (basic != null && basic.isObject()) {
                candidateName = text(basic, "name");
            }
        }
        // 1) 逐题评分
        ArrayNode itemScores = objectMapper.createArrayNode();
        ArrayNode reportItems = objectMapper.createArrayNode();
        for (int i = 0; i < rawItems.size(); i++) {
            JsonNode raw = rawItems.get(i);
            if (raw == null || !raw.isObject()) {
                recordFailure(taskId, inviteId, eventId, "第 " + (i + 1) + " 题格式不合法", traceId);
                return;
            }
            String questionText = text(raw, "question");
            if (questionText == null) {
                recordFailure(taskId, inviteId, eventId, "第 " + (i + 1) + " 题缺少 question", traceId);
                return;
            }
            int index = raw.hasNonNull("index") && raw.get("index").canConvertToInt() ? raw.get("index").asInt() : i;
            String dimension = text(raw, "dimension");
            String dimensionText = dimension == null ? "" : dimension;
            String answer = raw.hasNonNull("answer") ? raw.get("answer").asText() : "";
            String followupQuestion = text(raw, "followupQuestion");
            String followupAnswer = text(raw, "followupAnswer");

            ObjectNode scoreBody = objectMapper.createObjectNode();
            ObjectNode questionNode = scoreBody.putObject("question");
            questionNode.put("index", index);
            questionNode.put("text", questionText);
            if (!dimensionText.isBlank()) {
                questionNode.put("dimension", dimensionText);
            }
            scoreBody.put("answer", answer == null ? "" : answer);
            if (followupQuestion != null) {
                scoreBody.put("followupQuestion", followupQuestion);
            }
            if (followupAnswer != null) {
                scoreBody.put("followupAnswer", followupAnswer);
            }
            JsonNode scoreResult = null;
            String lastError = null;
            for (int attempt = 1; attempt <= ITEM_MAX_ATTEMPTS; attempt++) {
                try {
                    scoreResult = scoreWithQuota(scoreBody, traceId);
                    break;
                } catch (Exception ex) {
                    lastError = errorMessage(ex);
                    log.warn("AI 作答评分失败 inviteId={} eventId={} questionIndex={} attempt={}/{} error={}",
                            inviteId, eventId, index, attempt, ITEM_MAX_ATTEMPTS, lastError);
                    incrementRetryQuietly(taskId);
                    if (attempt < ITEM_MAX_ATTEMPTS) {
                        try {
                            sleeper.sleep(ITEM_RETRY_DELAY_MS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            lastError = "AI 作答评分被中断";
                            scoreResult = null;
                            break;
                        }
                    }
                }
            }
            if (scoreResult == null) {
                recordFailure(taskId, inviteId, eventId,
                        "第 " + (index + 1) + " 题评分失败: "
                                + (lastError == null || lastError.isBlank() ? "未知错误" : lastError), traceId);
                return;
            }
            String scoreDimension = text(scoreResult, "dimension");
            if (scoreDimension == null) {
                scoreDimension = dimensionText;
            }
            int scoreValue = scoreResult.get("score").asInt();
            String comment = scoreResult.hasNonNull("comment") ? scoreResult.get("comment").asText() : "";
            JsonNode coveredRaw = scoreResult.get("coveredPoints");
            ArrayNode coveredPoints = objectMapper.createArrayNode();
            if (coveredRaw != null && coveredRaw.isArray()) {
                coveredRaw.forEach(coveredPoints::add);
            }
            ObjectNode itemScore = itemScores.addObject();
            itemScore.put("index", index);
            itemScore.put("dimension", scoreDimension);
            itemScore.put("score", scoreValue);
            itemScore.put("comment", comment);
            itemScore.set("coveredPoints", coveredPoints);

            ObjectNode reportItem = reportItems.addObject();
            reportItem.put("index", index);
            reportItem.put("question", questionText);
            reportItem.put("dimension", dimensionText);
            reportItem.put("answer", answer == null ? "" : answer);
            if (followupQuestion != null) {
                reportItem.put("followupQuestion", followupQuestion);
            }
            if (followupAnswer != null) {
                reportItem.put("followupAnswer", followupAnswer);
            }
            ObjectNode scoreNode = reportItem.putObject("score");
            scoreNode.put("dimension", scoreDimension);
            scoreNode.put("score", scoreValue);
            scoreNode.put("comment", comment);
            log.info("逐题评分完成 inviteId={} eventId={} questionIndex={} score={} traceId={}",
                    inviteId, eventId, index, scoreValue, traceId);
        }
        // 2) 汇总生成评估报告：失败重试 2 次（间隔 1s / 2s）
        ObjectNode reportBody = objectMapper.createObjectNode();
        reportBody.put("jobTitle", jobTitle);
        if (candidateName != null) {
            reportBody.put("candidateName", candidateName);
        }
        reportBody.set("items", reportItems);
        JsonNode report = null;
        String lastError = null;
        for (int attempt = 1; attempt <= REPORT_MAX_ATTEMPTS; attempt++) {
            try {
                report = reportWithQuota(reportBody, traceId);
                break;
            } catch (Exception ex) {
                lastError = errorMessage(ex);
                log.warn("AI 面试评估报告失败 inviteId={} eventId={} attempt={}/{} error={}",
                        inviteId, eventId, attempt, REPORT_MAX_ATTEMPTS, lastError);
                incrementRetryQuietly(taskId);
                if (attempt < REPORT_MAX_ATTEMPTS) {
                    try {
                        sleeper.sleep(REPORT_RETRY_DELAYS_MS[attempt - 1]);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        lastError = "AI 面试评估报告被中断";
                        report = null;
                        break;
                    }
                }
            }
        }
        if (report == null) {
            recordFailure(taskId, inviteId, eventId,
                    "评估报告生成失败: " + (lastError == null || lastError.isBlank() ? "未知错误" : lastError),
                    traceId);
            return;
        }
        // 3) 回写 application-service 内部接口（不调用 report 接口则报告保持未就绪）
        try {
            applicationClient.postInterviewReport(inviteId, report, itemScores, traceId);
        } catch (Exception ex) {
            log.error("回写评估报告失败 inviteId={} eventId={} traceId={}: {}",
                    inviteId, eventId, traceId, ex.getMessage());
            recordFailure(taskId, inviteId, eventId, "回写评估报告失败: " + ex.getMessage(), traceId);
            return;
        }
        int overallScore = report.path("overallScore").asInt();
        String outputJson;
        try {
            ObjectNode output = objectMapper.createObjectNode();
            output.put("overallScore", overallScore);
            outputJson = objectMapper.writeValueAsString(output);
        } catch (JsonProcessingException ex) {
            outputJson = "{\"overallScore\":" + overallScore + "}";
        }
        try {
            hubTaskRepository.markDone(taskId, outputJson);
            log.info("面试评估完成并回写 inviteId={} eventId={} overallScore={} itemCount={} traceId={}",
                    inviteId, eventId, overallScore, rawItems.size(), traceId);
        } catch (Exception ex) {
            log.error("更新 hub_task DONE 失败 taskId={} inviteId={} eventId={}", taskId, inviteId, eventId, ex);
        }
    }

    /**
     * 以高优先级（面试类）获取 AI 并发配额后调用逐题评分；获取超时视为本次 AI 失败走既有重试路径。
     */
    private JsonNode scoreWithQuota(JsonNode scoreBody, String traceId) {
        if (!aiQuotaGate.acquire(true, aiQuotaGate.acquireTimeoutMs())) {
            throw new UpstreamException("等待 AI 配额超时");
        }
        try {
            return aiInterviewClient.score(scoreBody, traceId);
        } finally {
            aiQuotaGate.release(true);
        }
    }

    /**
     * 以高优先级（面试类）获取 AI 并发配额后调用评估报告生成；获取超时视为本次 AI 失败走既有重试路径。
     */
    private JsonNode reportWithQuota(JsonNode reportBody, String traceId) {
        if (!aiQuotaGate.acquire(true, aiQuotaGate.acquireTimeoutMs())) {
            throw new UpstreamException("等待 AI 配额超时");
        }
        try {
            return aiInterviewClient.report(reportBody, traceId);
        } finally {
            aiQuotaGate.release(true);
        }
    }

    /**
     * 终失败：更新 hub_task FAILED 并记日志（不重投；不调用 report 接口）。
     */
    private void recordFailure(long taskId, String inviteId, String eventId, String error, String traceId) {
        String safeError = error == null || error.isBlank() ? "面试评估失败" : error;
        try {
            hubTaskRepository.markFailed(taskId, truncate(safeError, 2000));
        } catch (Exception ex) {
            log.error("更新 hub_task FAILED 失败 taskId={} inviteId={} eventId={}", taskId, inviteId, eventId, ex);
        }
        log.error("面试评估终失败 inviteId={} eventId={} traceId={} error={}", inviteId, eventId, traceId, safeError);
    }

    private void incrementRetryQuietly(long taskId) {
        try {
            hubTaskRepository.incrementRetry(taskId);
        } catch (Exception ex) {
            log.warn("更新 hub_task retry_count 失败 taskId={}: {}", taskId, ex.getMessage());
        }
    }

    private static String errorMessage(Exception ex) {
        return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
    }

    private static String asIdText(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText();
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String sanitizeTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return TraceContext.newTraceId();
        }
        String trimmed = traceId.trim();
        if (trimmed.length() > 64) {
            trimmed = trimmed.substring(0, 64);
        }
        StringBuilder safe = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                safe.append(c);
            }
        }
        return safe.length() == 0 ? TraceContext.newTraceId() : safe.toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }
}
