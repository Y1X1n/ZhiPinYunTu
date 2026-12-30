package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.hub.client.TalentHubClient;
import com.zhipinyuntu.hub.client.TalentHubException;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 国金人才域 AI 异步任务统一处理器（TALENT_CONTRACTS §5 / §7.1）：
 *
 * <ol>
 *   <li>解析信封 {@code {eventId, traceId, payload}}，校验 {@code eventId} 与必需字段
 *       （coach {@code sessionId+taskToken}、inventory {@code batchId+taskToken}、dev {@code planId+taskToken}），
 *       缺失或非法直接忽略并记 warn；</li>
 *   <li>JVM 进程内并发锁 {@code ConcurrentHashMap.putIfAbsent(taskType:bizId[:coachTask], TRUE)}（{@code finally} remove），
 *       已持有锁直接跳过；随后 {@code insertIfAbsent(taskType, String.valueOf(bizId), eventId, payloadJson, traceId)}
 *       做 event_id 幂等去重（插入即 status='RUNNING'），已存在直接返回；</li>
 *   <li>GET talent-service 拉取输入快照（取 {@code data} 并补 traceId）→ 经 {@link AiQuotaGate} 配额闸调 AI
 *       （coach 走高优先级配额，inventory/dev 走批量配额；read 超时由 {@link TalentHubClient} 保证为 150s/120s/120s）。
 *       网络/超时/5xx 等可重试错误最多共尝试 3 次（退避 2s、4s），403 等不可重试错误直接判失败；</li>
 *   <li>成功：组装契约回写 body POST 回 talent-service，HTTP 2xx 且 {@code code==0} 后更新 {@code hub_tasks} DONE
 *       （output 只存 {@code overallScore} / {@code summarySource} / {@code outcomeType} 等摘要，不存大段正文）；</li>
 *   <li>终失败：尽最大努力向对应回调 URL 发一次 {@code status="FAILED"} 回调（{@code errorMessage ≤ 300} 字），
 *       并更新 {@code hub_tasks} FAILED；业务回写自身返回 {@code code!=0} 时只记 warn 并按未生效落 FAILED，不反复重发轰炸。</li>
 * </ol>
 *
 * <p>所有异常均在本类内部吞掉并记日志，绝不外抛给 Kafka 容器（防无限重投）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class TalentAiTaskProcessor {

    private static final Logger log = LoggerFactory.getLogger(TalentAiTaskProcessor.class);

    /** AI 调用最大尝试次数：首次 + 重试 2 次。 */
    public static final int AI_MAX_ATTEMPTS = 3;
    /** AI 重试退避（毫秒）：第 1 次失败后 2s，第 2 次失败后 4s。 */
    public static final long[] AI_RETRY_DELAYS_MS = {2000L, 4000L};
    /** 回写 FAILED body 中 errorMessage 最大长度（契约 ≤300）。 */
    public static final int CALLBACK_ERROR_MAX_LEN = 300;
    /** hub_tasks.error_msg 落库最大长度。 */
    static final int HUB_ERROR_MAX_LEN = 2000;

    private static final Pattern EXPLICIT_NON_RETRYABLE_HTTP =
            Pattern.compile("(?:status\\s*[=:]?\\s*|HTTP\\s+)(400|401|403|404|422)(?![0-9])");

    private final HubTaskRepository hubTaskRepository;
    private final TalentHubClient talentHubClient;
    private final AiQuotaGate aiQuotaGate;
    private final ObjectMapper objectMapper;
    private final Sleeper sleeper;
    private final ConcurrentHashMap<String, Boolean> inFlightLocks = new ConcurrentHashMap<>();

    public TalentAiTaskProcessor(HubTaskRepository hubTaskRepository,
                                 TalentHubClient talentHubClient,
                                 AiQuotaGate aiQuotaGate,
                                 ObjectMapper objectMapper,
                                 Sleeper sleeper) {
        this.hubTaskRepository = hubTaskRepository;
        this.talentHubClient = talentHubClient;
        this.aiQuotaGate = aiQuotaGate;
        this.objectMapper = objectMapper;
        this.sleeper = sleeper;
    }

    /** 处理 {@code zpy.talent.coach.completed}（对练完成，触发对练报告评估）。 */
    public void handleCoachCompleted(String message) {
        handle(HubTaskRepository.TASK_TYPE_TALENT_COACH_EVALUATE, message);
    }

    /** 处理 {@code zpy.talent.insight.requested}（盘点洞察请求）。 */
    public void handleInventoryInsightRequested(String message) {
        handle(HubTaskRepository.TASK_TYPE_TALENT_INVENTORY_INSIGHT, message);
    }

    /** 处理 {@code zpy.talent.devplan.requested}（发展建议请求）。 */
    public void handleDevPlanRequested(String message) {
        handle(HubTaskRepository.TASK_TYPE_TALENT_DEV_PLAN, message);
    }

    /**
     * 统一入口：按 {@code taskType} 处理一条 Kafka UTF-8 JSON 信封，吞掉一切异常。
     */
    public void handle(String taskType, String message) {
        TaskKind kind = TaskKind.fromTaskType(taskType);
        if (kind == null) {
            log.warn("忽略未知的人才域任务类型 taskType={}", taskType);
            return;
        }
        if (message == null || message.isBlank()) {
            log.warn("忽略空的人才域任务消息 taskType={}", taskType);
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(message);
        } catch (Exception ex) {
            log.warn("忽略无法解析的人才域任务消息 taskType={}: {}", taskType, abbreviate(message, 200));
            return;
        }
        if (root == null || !root.isObject()) {
            log.warn("忽略非对象人才域任务消息 taskType={}", taskType);
            return;
        }
        String eventId = text(root, "eventId");
        if (eventId == null) {
            log.warn("忽略缺少 eventId 的人才域任务消息 taskType={}", taskType);
            return;
        }
        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            log.warn("忽略缺少 payload 的人才域任务消息 taskType={} eventId={}", taskType, eventId);
            return;
        }
        Long bizId = positiveId(payload.get(kind.idField));
        if (bizId == null) {
            log.warn("忽略缺少或非法 {} 的人才域任务消息 taskType={} eventId={}", kind.idField, taskType, eventId);
            return;
        }
        String taskToken = text(payload, "taskToken");
        if (taskToken == null) {
            log.warn("忽略缺少 taskToken 的人才域任务消息 taskType={} eventId={} bizId={}", taskType, eventId, bizId);
            return;
        }
        String dataHash = text(payload, "dataHash");
        String traceId = sanitizeTraceId(text(root, "traceId"));
        TraceContext.put(traceId);
        // A prior attempt can still be running when a timed-out session is retried.
        String lockKey = taskType + ":" + bizId + (kind == TaskKind.COACH ? ":" + taskToken : "");
        boolean locked = false;
        try {
            log.info("收到人才域异步任务 taskType={} bizId={} eventId={} traceId={}", taskType, bizId, eventId, traceId);
            if (inFlightLocks.putIfAbsent(lockKey, Boolean.TRUE) != null) {
                log.info("同业务任务正在本实例执行，跳过并发重入 taskType={} bizId={} eventId={} traceId={}",
                        taskType, bizId, eventId, traceId);
                return;
            }
            locked = true;
            String payloadJson;
            try {
                payloadJson = objectMapper.writeValueAsString(payload);
            } catch (JsonProcessingException ex) {
                payloadJson = payload.toString();
            }
            Optional<Long> taskIdOpt = hubTaskRepository.insertIfAbsent(
                    taskType, String.valueOf(bizId), eventId, payloadJson, traceId);
            if (taskIdOpt == null || taskIdOpt.isEmpty()) {
                log.info("事件重复（eventId 已处理），跳过 taskType={} bizId={} eventId={} traceId={}",
                        taskType, bizId, eventId, traceId);
                return;
            }
            process(taskIdOpt.get(), kind, bizId, taskToken, dataHash, traceId);
        } catch (Exception ex) {
            log.error("人才域异步任务处理异常（已吞掉，不重投） taskType={} bizId={} eventId={} traceId={}",
                    taskType, bizId, eventId, traceId, ex);
        } finally {
            if (locked) {
                inFlightLocks.remove(lockKey);
            }
            TraceContext.clear();
        }
    }

    private void process(long taskId, TaskKind kind, long bizId, String taskToken,
                         String dataHash, String traceId) {
        // insertIfAbsent 已落 status='RUNNING'；下面执行拉输入 → 配额闸 + AI → 回写 → markDone/markFailed
        ObjectNode aiInput = null;
        JsonNode aiResult = null;
        String lastError = null;
        for (int attempt = 1; attempt <= AI_MAX_ATTEMPTS; attempt++) {
            if (attempt == 1 || kind == TaskKind.COACH) {
                try {
                    ObjectNode input = fetchInput(kind, bizId, taskToken, traceId);
                    if (input == null) {
                        throw new TalentHubException("拉取输入快照返回空或非对象 data", false, null);
                    }
                    if (kind == TaskKind.COACH && !input.path("applied").asBoolean(true)) {
                        // A delayed event or a superseded AI retry must not consume quota or send a callback.
                        markHubFailedQuietly(taskId, "对练任务已失效", kind, bizId, traceId);
                        return;
                    }
                    aiInput = input.deepCopy();
                    if (aiInput.path("traceId").asText("").isBlank()) aiInput.put("traceId", traceId);
                } catch (Exception ex) {
                    recordFailure(taskId, kind, bizId, taskToken, dataHash,
                            "拉取输入快照失败: " + errorMessage(ex), traceId, true);
                    return;
                }
            }
            try {
                if (!aiQuotaGate.acquire(kind.highPriority, aiQuotaGate.acquireTimeoutMs())) {
                    throw new TalentHubException("等待 AI 配额超时", true, null);
                }
                try {
                    // The previous check predates a potentially long permit wait.
                    if (kind == TaskKind.COACH && !talentHubClient.isCurrentCoachTask(bizId, taskToken, traceId)) {
                        markHubFailedQuietly(taskId, "对练任务已失效", kind, bizId, traceId);
                        return;
                    }
                    aiResult = switch (kind) {
                        case COACH -> talentHubClient.coachEvaluate(aiInput, traceId);
                        case INVENTORY -> talentHubClient.inventoryInsight(aiInput, traceId);
                        case DEV -> talentHubClient.devPlan(aiInput, traceId);
                    };
                } finally {
                    aiQuotaGate.release(kind.highPriority);
                }
                if (aiResult == null || !aiResult.isObject()) {
                    throw new TalentHubException("AI 返回非合法 JSON 对象", false, null);
                }
                break;
            } catch (Exception ex) {
                lastError = errorMessage(ex);
                boolean retryable = isRetryable(ex);
                log.warn("人才域 AI 调用失败 taskType={} bizId={} attempt={}/{} retryable={} traceId={} error={}",
                        kind.taskType, bizId, attempt, AI_MAX_ATTEMPTS, retryable, traceId, lastError);
                incrementRetryQuietly(taskId);
                aiResult = null;
                if (!retryable || attempt >= AI_MAX_ATTEMPTS) {
                    break;
                }
                try {
                    sleeper.sleep(AI_RETRY_DELAYS_MS[attempt - 1]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    lastError = (lastError == null ? "" : lastError + "; ") + "AI 重试退避被中断";
                    break;
                }
            }
        }
        if (aiResult == null) {
            recordFailure(taskId, kind, bizId, taskToken, dataHash,
                    lastError == null || lastError.isBlank() ? "AI 调用失败" : lastError, traceId, true);
            return;
        }

        ObjectNode doneBody = buildSuccessBody(kind, taskToken, dataHash, aiResult, traceId);
        try {
            postCallback(kind, bizId, doneBody, traceId);
        } catch (Exception ex) {
            // 下游回写未生效（含业务 code!=0）：客户端已记 warn，此处只落 FAILED，不重发回调轰炸
            String reason = "DONE 回写未生效: " + errorMessage(ex);
            log.warn("{} taskType={} bizId={} traceId={}（不反复重发回写）", reason, kind.taskType, bizId, traceId);
            markHubFailedQuietly(taskId, reason, kind, bizId, traceId);
            return;
        }

        String summaryJson = buildOutputSummary(kind, aiResult);
        try {
            hubTaskRepository.markDone(taskId, summaryJson);
            log.info("人才域 AI 任务完成并回写 taskType={} bizId={} traceId={} summary={}",
                    kind.taskType, bizId, traceId, summaryJson);
        } catch (Exception ex) {
            // 业务回写已 DONE 成功，hub_task 状态落库失败仅记日志，绝不补发 FAILED 回调
            log.error("更新 hub_task DONE 失败（业务已回写成功） taskType={} bizId={} taskId={} traceId={}",
                    kind.taskType, bizId, taskId, traceId, ex);
        }
    }

    private ObjectNode fetchInput(TaskKind kind, long bizId, String taskToken, String traceId) {
        return switch (kind) {
            case COACH -> talentHubClient.fetchCoachInput(bizId, taskToken, traceId);
            case INVENTORY -> talentHubClient.fetchInventoryInput(bizId, traceId);
            case DEV -> talentHubClient.fetchDevPlanInput(bizId, traceId);
        };
    }

    private void postCallback(TaskKind kind, long bizId, ObjectNode body, String traceId) {
        switch (kind) {
            case COACH -> talentHubClient.postCoachReportResult(bizId, body, traceId);
            case INVENTORY -> talentHubClient.postInventoryInsightResult(bizId, body, traceId);
            case DEV -> talentHubClient.postDevPlanResult(bizId, body, traceId);
        }
    }

    private ObjectNode buildSuccessBody(TaskKind kind, String taskToken, String dataHash,
                                        JsonNode aiResult, String traceId) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("taskToken", taskToken);
        switch (kind) {
            case COACH -> {
                body.put("status", "DONE");
                body.set("report", aiResult.deepCopy());
                setOrNull(body, "overallScore", aiResult.get("overallScore"));
                setOrNull(body, "dimensionScores", aiResult.get("dimensionScores"));
                setOrNull(body, "guardReport", aiResult.get("guardReport"));
                setOrNull(body, "promptVersion", aiResult.get("promptVersion"));
                setOrNull(body, "model", aiResult.get("model"));
                body.put("traceId", traceId);
            }
            case INVENTORY -> {
                putNullableText(body, "dataHash", dataHash);
                body.put("status", "DONE");
                body.set("aiInsight", aiResult.deepCopy());
                setOrNull(body, "guardReport", aiResult.get("guardReport"));
            }
            case DEV -> {
                body.put("status", "DONE");
                body.set("planResult", aiResult.deepCopy());
                setOrNull(body, "guardReport", aiResult.get("guardReport"));
            }
        }
        return body;
    }

    private ObjectNode buildFailureBody(TaskKind kind, String taskToken, String dataHash, String errorMessage) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("taskToken", taskToken);
        if (kind == TaskKind.INVENTORY) {
            putNullableText(body, "dataHash", dataHash);
        }
        body.put("status", "FAILED");
        body.put("errorMessage", errorMessage);
        return body;
    }

    private String buildOutputSummary(TaskKind kind, JsonNode aiResult) {
        ObjectNode summary = objectMapper.createObjectNode();
        switch (kind) {
            case COACH -> setOrNull(summary, "overallScore", aiResult.get("overallScore"));
            case INVENTORY -> {
                setOrNull(summary, "summarySource", aiResult.get("summarySource"));
                JsonNode clues = aiResult.get("analysisClues");
                if (clues != null && clues.isArray()) {
                    summary.put("clueCount", clues.size());
                }
            }
            case DEV -> setOrNull(summary, "outcomeType", aiResult.get("outcomeType"));
        }
        try {
            return objectMapper.writeValueAsString(summary);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private void recordFailure(long taskId, TaskKind kind, long bizId, String taskToken, String dataHash,
                               String error, String traceId, boolean sendFailedCallback) {
        String safeError = error == null || error.isBlank() ? "人才域 AI 任务执行失败" : error;
        String callbackError = truncate(safeError, CALLBACK_ERROR_MAX_LEN);
        if (sendFailedCallback) {
            try {
                ObjectNode failedBody = buildFailureBody(kind, taskToken, dataHash, callbackError);
                postCallback(kind, bizId, failedBody, traceId);
            } catch (Exception ex) {
                log.warn("FAILED 回调发送未成功（忽略，尽力而为） taskType={} bizId={} traceId={} error={}",
                        kind.taskType, bizId, traceId, ex.getMessage());
            }
        }
        markHubFailedQuietly(taskId, safeError, kind, bizId, traceId);
        log.error("人才域 AI 任务终失败 taskType={} bizId={} traceId={} error={}",
                kind.taskType, bizId, traceId, callbackError);
    }

    private void markHubFailedQuietly(long taskId, String error, TaskKind kind, long bizId, String traceId) {
        String safeError = error == null || error.isBlank() ? "人才域 AI 任务执行失败" : error;
        try {
            hubTaskRepository.markFailed(taskId, truncate(safeError, HUB_ERROR_MAX_LEN));
        } catch (Exception ex) {
            log.error("更新 hub_task FAILED 失败 taskType={} bizId={} taskId={} traceId={}",
                    kind.taskType, bizId, taskId, traceId, ex);
        }
    }

    private void incrementRetryQuietly(long taskId) {
        try {
            hubTaskRepository.incrementRetry(taskId);
        } catch (Exception ex) {
            log.warn("更新 hub_task retry_count 失败 taskId={}: {}", taskId, ex.getMessage());
        }
    }

    /**
     * 判断异常是否可重试：优先取 {@link TalentHubException#isRetryable()}（由客户端按 HTTP 状态/网络异常精确标记）；
     * 对非自定义异常（例如测试直接 mock 抛出的异常），仅当消息明确含 400/401/403/404/422 状态时判不可重试，其余按可重试处理。
     */
    static boolean isRetryable(Throwable ex) {
        if (ex instanceof TalentHubException the) {
            return the.isRetryable();
        }
        String msg = ex.getMessage();
        if (msg != null) {
            String trimmed = msg.trim();
            if (trimmed.startsWith("403") || EXPLICIT_NON_RETRYABLE_HTTP.matcher(trimmed).find()) {
                return false;
            }
        }
        return true;
    }

    private enum TaskKind {
        COACH(HubTaskRepository.TASK_TYPE_TALENT_COACH_EVALUATE, "sessionId", true),
        INVENTORY(HubTaskRepository.TASK_TYPE_TALENT_INVENTORY_INSIGHT, "batchId", false),
        DEV(HubTaskRepository.TASK_TYPE_TALENT_DEV_PLAN, "planId", false);

        private final String taskType;
        private final String idField;
        private final boolean highPriority;

        TaskKind(String taskType, String idField, boolean highPriority) {
            this.taskType = taskType;
            this.idField = idField;
            this.highPriority = highPriority;
        }

        static TaskKind fromTaskType(String taskType) {
            if (taskType == null) {
                return null;
            }
            for (TaskKind kind : values()) {
                if (kind.taskType.equals(taskType)) {
                    return kind;
                }
            }
            return null;
        }
    }

    private static void setOrNull(ObjectNode target, String field, JsonNode value) {
        target.set(field, value == null || value.isMissingNode() ? NullNode.getInstance() : value);
    }

    private static void putNullableText(ObjectNode target, String field, String value) {
        if (value == null) {
            target.putNull(field);
        } else {
            target.put(field, value);
        }
    }

    private static Long positiveId(JsonNode node) {
        if (node == null || node.isNull() || node.isBoolean() || node.isContainerNode()) {
            return null;
        }
        try {
            if (node.isIntegralNumber()) {
                if (!node.canConvertToLong()) {
                    return null;
                }
                long value = node.longValue();
                return value > 0 ? value : null;
            }
            if (node.isTextual()) {
                String s = node.asText().trim();
                if (!s.matches("[0-9]{1,18}")) {
                    return null;
                }
                long value = Long.parseLong(s);
                return value > 0 ? value : null;
            }
            return null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode() || value.isBoolean()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    private static String errorMessage(Exception ex) {
        String msg = ex.getMessage();
        return msg == null || msg.isBlank() ? ex.getClass().getSimpleName() : msg;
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
