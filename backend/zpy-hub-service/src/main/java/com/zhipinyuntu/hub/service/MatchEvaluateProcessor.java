package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.hub.client.AiEvaluateClient;
import com.zhipinyuntu.hub.client.ApplicationClient;
import com.zhipinyuntu.hub.client.UpstreamException;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 投递成功事件处理（M1_CONTRACTS §7，6 步编排）：
 *
 * <ol>
 *   <li>解析信封 {@code {eventId, eventType, occurredAt, traceId, payload:{applicationId, seekerUserId, job, resume}}}；
 *       幂等插入 {@code hub_tasks(task_type='MATCH_EVALUATE', biz_id=applicationId, event_id=eventId,
 *       status='RUNNING', input=payloadJson)} ON CONFLICT (event_id) DO NOTHING，已存在（重复消费）直接返回；</li>
 *   <li>best-effort 调 application-service {@code match-status {status:"RUNNING"}}（失败忽略）；</li>
 *   <li>调 AI {@code POST /api/ai/matching/evaluate}（超时 90s；失败重试 2 次，间隔 1s / 2s）；</li>
 *   <li>成功：调 {@code match-result {success:true, score, dimensions, reason}}，更新 hub_task
 *       {@code status=DONE, output=结果 JSON}；</li>
 *   <li>终失败（含回写失败）：best-effort 调 {@code match-result {success:false, error}}，更新 hub_task
 *       {@code status=FAILED, error_msg}，记日志（不向外抛异常，避免 Kafka 无限重投）；</li>
 *   <li>任务记录 {@code trace_id}；每步日志带 applicationId / eventId / traceId。</li>
 * </ol>
 *
 * @author zhipinyuntu
 */
@Service
public class MatchEvaluateProcessor {

    private static final Logger log = LoggerFactory.getLogger(MatchEvaluateProcessor.class);

    /** 任务类型（hub_tasks.task_type）。 */
    public static final String TASK_TYPE = HubTaskRepository.TASK_TYPE_MATCH_EVALUATE;
    /** AI 评估最大尝试次数：首次 + 重试 2 次。 */
    public static final int MAX_ATTEMPTS = 3;
    /** 重试间隔（毫秒）：第 1 次失败后 1s，第 2 次失败后 2s。 */
    static final long[] RETRY_DELAYS_MS = {1000L, 2000L};

    private final HubTaskRepository hubTaskRepository;
    private final ApplicationClient applicationClient;
    private final AiEvaluateClient aiEvaluateClient;
    private final ObjectMapper objectMapper;
    private final Sleeper sleeper;
    private final AiQuotaGate aiQuotaGate;

    public MatchEvaluateProcessor(HubTaskRepository hubTaskRepository,
                                  ApplicationClient applicationClient,
                                  AiEvaluateClient aiEvaluateClient,
                                  ObjectMapper objectMapper,
                                  Sleeper sleeper,
                                  AiQuotaGate aiQuotaGate) {
        this.hubTaskRepository = hubTaskRepository;
        this.applicationClient = applicationClient;
        this.aiEvaluateClient = aiEvaluateClient;
        this.objectMapper = objectMapper;
        this.sleeper = sleeper;
        this.aiQuotaGate = aiQuotaGate;
    }

    /**
     * 处理一条 Kafka 消息（UTF-8 JSON 信封）。所有异常在方法内消化并记日志，不向外抛出。
     */
    public void handle(String message) {
        if (message == null || message.isBlank()) {
            log.warn("忽略空投递事件消息");
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(message);
        } catch (Exception ex) {
            log.warn("忽略无法解析的投递事件消息: {}", abbreviate(message, 200));
            return;
        }
        if (root == null || !root.isObject()) {
            log.warn("忽略非对象投递事件消息: {}", abbreviate(message, 200));
            return;
        }
        String eventId = text(root, "eventId");
        if (eventId == null) {
            log.warn("忽略缺少 eventId 的投递事件消息");
            return;
        }
        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            log.warn("忽略缺少 payload 的投递事件 eventId={}", eventId);
            return;
        }
        JsonNode appIdNode = payload.get("applicationId");
        String applicationId = appIdNode == null || appIdNode.isNull() ? null : appIdNode.asText();
        if (applicationId != null) {
            applicationId = applicationId.trim();
        }
        if (applicationId == null || applicationId.isEmpty()) {
            log.warn("忽略缺少 applicationId 的投递事件 eventId={}", eventId);
            return;
        }
        String eventType = text(root, "eventType");
        String traceId = sanitizeTraceId(text(root, "traceId"));
        TraceContext.put(traceId);
        try {
            log.info("收到投递成功事件 applicationId={} eventId={} eventType={} traceId={}",
                    applicationId, eventId, eventType, traceId);
            String payloadJson;
            try {
                payloadJson = objectMapper.writeValueAsString(payload);
            } catch (JsonProcessingException ex) {
                payloadJson = payload.toString();
            }
            Optional<Long> taskId = hubTaskRepository.insertIfAbsent(
                    TASK_TYPE, applicationId, eventId, payloadJson, traceId);
            if (taskId.isEmpty()) {
                log.info("投递事件重复（eventId 已处理），跳过 applicationId={} eventId={} traceId={}",
                        applicationId, eventId, traceId);
                return;
            }
            process(taskId.get(), applicationId, payload, eventId, traceId);
        } catch (Exception ex) {
            // 不向外抛异常：避免 Kafka 容器无限重投（终失败已记录 hub_task / 日志）
            log.error("处理投递事件异常（已忽略，不重投） applicationId={} eventId={} traceId={}",
                    applicationId, eventId, traceId, ex);
        } finally {
            TraceContext.clear();
        }
    }

    private void process(long taskId, String applicationId, JsonNode payload, String eventId, String traceId) {
        // 2. best-effort 通知 application-service 进入匹配评估（失败忽略）
        if (isNumericId(applicationId)) {
            try {
                applicationClient.matchStatus(applicationId, traceId);
                log.info("已通知投递服务进入匹配评估 applicationId={} eventId={} traceId={}",
                        applicationId, eventId, traceId);
            } catch (Exception ex) {
                log.warn("通知投递服务进入匹配评估失败（忽略） applicationId={} eventId={}: {}",
                        applicationId, eventId, ex.getMessage());
            }
        } else {
            log.warn("applicationId 非数字，跳过 match-status applicationId={} eventId={}", applicationId, eventId);
        }

        // 3. 调 AI 匹配评估：超时 90s；失败重试 2 次（间隔 1s / 2s）
        JsonNode result = null;
        String lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                result = evaluateOnce(payload, applicationId, traceId);
                break;
            } catch (Exception ex) {
                lastError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                log.warn("AI 匹配评估失败 applicationId={} eventId={} attempt={}/{} error={}",
                        applicationId, eventId, attempt, MAX_ATTEMPTS, lastError);
                incrementRetryQuietly(taskId);
                if (attempt < MAX_ATTEMPTS) {
                    try {
                        sleeper.sleep(RETRY_DELAYS_MS[attempt - 1]);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        lastError = "AI 匹配评估被中断";
                        result = null;
                        break;
                    }
                }
            }
        }
        if (result == null) {
            recordFailure(taskId, applicationId, eventId,
                    lastError == null || lastError.isBlank() ? "匹配评估失败" : lastError, traceId);
            return;
        }

        // 4. 成功：回写 match-result {success:true,...}，更新 hub_task DONE(output)
        String outputJson;
        try {
            outputJson = objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException ex) {
            recordFailure(taskId, applicationId, eventId, "AI 结果序列化失败", traceId);
            return;
        }
        try {
            applicationClient.matchResultSuccess(applicationId, result, traceId);
        } catch (Exception ex) {
            log.error("回写匹配成功结果失败 applicationId={} eventId={} traceId={}: {}",
                    applicationId, eventId, traceId, ex.getMessage());
            recordFailure(taskId, applicationId, eventId, "回写匹配结果失败: " + ex.getMessage(), traceId);
            return;
        }
        try {
            hubTaskRepository.markDone(taskId, outputJson);
            log.info("匹配评估完成并回写 applicationId={} eventId={} score={} traceId={}",
                    applicationId, eventId, result.path("score").asInt(), traceId);
        } catch (Exception ex) {
            log.error("更新 hub_task DONE 失败 taskId={} applicationId={} eventId={}",
                    taskId, applicationId, eventId, ex);
        }
    }

    /**
     * 单次 AI 评估：组装契约请求体 {@code {applicationId, job:{title, description, profile, city, category,
     * experience, education, salaryMin, salaryMax}, resume}} 并校验必要字段。
     */
    private JsonNode evaluateOnce(JsonNode payload, String applicationId, String traceId) {
        JsonNode job = payload.get("job");
        if (job == null || !job.isObject()) {
            throw new UpstreamException("事件缺少 job 字段");
        }
        JsonNode title = job.get("title");
        if (title == null || title.isNull() || title.asText().isBlank()) {
            throw new UpstreamException("事件缺少 job.title");
        }
        JsonNode resume = payload.get("resume");
        if (resume == null || !resume.isObject()) {
            throw new UpstreamException("事件缺少 resume 简历快照");
        }
        ObjectNode body = objectMapper.createObjectNode();
        if (isNumericId(applicationId)) {
            try {
                body.put("applicationId", Long.parseLong(applicationId));
            } catch (NumberFormatException ex) {
                body.put("applicationId", applicationId);
            }
        } else {
            body.put("applicationId", applicationId);
        }
        ObjectNode jobNode = body.putObject("job");
        jobNode.put("title", title.asText().trim());
        copyText(job, "description", jobNode);
        copyText(job, "city", jobNode);
        copyText(job, "category", jobNode);
        copyText(job, "experience", jobNode);
        copyText(job, "education", jobNode);
        copyObject(job, "profile", jobNode);
        copyNumber(job, "salaryMin", jobNode);
        copyNumber(job, "salaryMax", jobNode);
        body.set("resume", resume);
        return evaluateWithQuota(body, traceId);
    }

    /**
     * 以低优先级（批量匹配）获取 AI 并发配额后调用 AI；获取超时视为本次 AI 失败走既有重试路径。
     */
    private JsonNode evaluateWithQuota(JsonNode body, String traceId) {
        if (!aiQuotaGate.acquire(false, aiQuotaGate.acquireTimeoutMs())) {
            throw new UpstreamException("等待 AI 配额超时");
        }
        try {
            return aiEvaluateClient.evaluate(body, traceId);
        } finally {
            aiQuotaGate.release(false);
        }
    }

    /**
     * 终失败：best-effort 回写 match-result {success:false, error}，更新 hub_task FAILED 并记日志。
     */
    private void recordFailure(long taskId, String applicationId, String eventId, String error, String traceId) {
        String safeError = error == null || error.isBlank() ? "匹配评估失败" : error;
        if (isNumericId(applicationId)) {
            try {
                applicationClient.matchResultFailure(applicationId, truncate(safeError, 1000), traceId);
            } catch (Exception ex) {
                log.warn("回写匹配失败结果失败（忽略） applicationId={} eventId={}: {}",
                        applicationId, eventId, ex.getMessage());
            }
        }
        try {
            hubTaskRepository.markFailed(taskId, truncate(safeError, 2000));
        } catch (Exception ex) {
            log.error("更新 hub_task FAILED 失败 taskId={} applicationId={} eventId={}",
                    taskId, applicationId, eventId, ex);
        }
        log.error("投递匹配评估终失败 applicationId={} eventId={} traceId={} error={}",
                applicationId, eventId, traceId, safeError);
    }

    private void incrementRetryQuietly(long taskId) {
        try {
            hubTaskRepository.incrementRetry(taskId);
        } catch (Exception ex) {
            log.warn("更新 hub_task retry_count 失败 taskId={}: {}", taskId, ex.getMessage());
        }
    }

    private static void copyText(JsonNode source, String field, ObjectNode target) {
        JsonNode value = source.get(field);
        if (value == null || value.isNull()) {
            return;
        }
        String text = value.asText();
        if (text != null && !text.isBlank()) {
            target.put(field, text);
        }
    }

    private static void copyObject(JsonNode source, String field, ObjectNode target) {
        JsonNode value = source.get(field);
        if (value != null && value.isObject()) {
            target.set(field, value);
        }
    }

    private static void copyNumber(JsonNode source, String field, ObjectNode target) {
        JsonNode value = source.get(field);
        if (value != null && value.isNumber()) {
            target.set(field, value);
        }
    }

    private static boolean isNumericId(String value) {
        return value != null && value.matches("\\d{1,18}");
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
        if (value == null || value.isNull()) {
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
