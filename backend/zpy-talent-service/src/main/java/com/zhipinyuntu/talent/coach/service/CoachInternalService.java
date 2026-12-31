package com.zhipinyuntu.talent.coach.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.rulecfg.RuleConfigValidator;
import com.zhipinyuntu.talent.coach.JsonSupport;
import com.zhipinyuntu.talent.coach.domain.CoachSessionRow;
import com.zhipinyuntu.talent.coach.repository.CoachJdbcRepository;
import com.zhipinyuntu.talent.coach.repository.CoachSessionDocRepository;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * COACH 内部接口业务（供 Hub 拉取评估输入、回写报告；控制器以 @InternalApi + X-Internal-Token 鉴权，不走用户守卫）。
 */
@Service
public class CoachInternalService {

    private static final Logger log = LoggerFactory.getLogger(CoachInternalService.class);
    private static final BigDecimal SCORE_TOLERANCE = new BigDecimal("0.1");

    private final CoachJdbcRepository repo;
    private final CoachSessionDocRepository docRepo;
    private final CoachRuleEngine ruleEngine;
    private final CoachOfflineReportGenerator offlineReportGenerator;
    private final TalentAuditService auditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public CoachInternalService(CoachJdbcRepository repo,
                                CoachSessionDocRepository docRepo,
                                CoachRuleEngine ruleEngine,
                                CoachOfflineReportGenerator offlineReportGenerator,
                                TalentAuditService auditService,
                                ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager) {
        this.repo = repo;
        this.docRepo = docRepo;
        this.ruleEngine = ruleEngine;
        this.offlineReportGenerator = offlineReportGenerator;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // GET /{id}/eval-input
    // ------------------------------------------------------------------

    public boolean isCurrentReportTask(long sessionId, String taskToken) {
        return isCurrentReportTask(repo.findSessionGlobal(sessionId), taskToken);
    }

    private static boolean isCurrentReportTask(CoachSessionRow session, String token) {
        return session != null && token != null && !token.isBlank()
                && token.equals(session.activeReportToken())
                && CoachConstants.ST_GENERATING_REPORT.equals(session.status());
    }

    public Map<String, Object> buildEvalInput(long sessionId, String taskToken) {
        CoachSessionRow session = repo.findSessionGlobal(sessionId);
        if (session == null) {
            throw new BizException(TalentErrorCode.COACH_SESSION_NOT_FOUND);
        }
        if (!isCurrentReportTask(session, taskToken)) {
            return notApplied("STALE_OR_STATUS_MISMATCH");
        }
        // Only the conditional report completion may persist recomputed metrics.
        return buildEvalInputForSession(session, scoringTurns(session));
    }

    /** Read an existing, complete transcript once. Scoring must never initialize or repair a document. */
    private List<Map<String, Object>> scoringTurns(CoachSessionRow session) {
        var doc = docRepo.findDoc(session.id());
        int expected = session.turnCount() == null ? 0 : session.turnCount();
        if (expected < 2 || doc == null || !sameNumber(doc.get("sessionId"), session.id())
                || !sameNumber(doc.get("companyId"), session.companyId())
                || !sameNumber(doc.get("interviewerUserId"), session.interviewerUserId())
                || !sameNumber(doc.get("turnCount"), expected)
                || !(doc.get("turns") instanceof List<?> raw) || raw.size() != expected) {
            throw incompleteTranscript();
        }
        var turns = CoachSessionDocRepository.turnsOf(doc);
        if (turns.size() != expected) throw incompleteTranscript();
        turns.sort(Comparator.comparingInt(t -> t.get("turnNo") instanceof Number n ? n.intValue() : 0));
        for (int index = 0; index < turns.size(); index++) {
            var turn = turns.get(index);
            if (!sameNumber(turn.get("turnNo"), index + 1)
                    || !sameNumber(turn.get("sessionId"), session.id())
                    || !(turn.get("text") instanceof String question) || question.isBlank()
                    || !(turn.get("candidateText") instanceof String answer) || answer.isBlank()) {
                throw incompleteTranscript();
            }
        }
        return turns;
    }

    private static boolean sameNumber(Object actual, Number expected) {
        return actual instanceof Number && expected != null && expected.toString().equals(actual.toString());
    }

    private static final String MISSING_TRANSCRIPT = "对练记录缺失或轮次不一致，请核对并恢复后重试";

    private static String reportFailureMessage(RuntimeException failure, String fallback) {
        return failure instanceof BizException biz && biz.getCode() == TalentErrorCode.COACH_TURNS_INSUFFICIENT.code()
                ? MISSING_TRANSCRIPT : fallback;
    }

    private static BizException incompleteTranscript() {
        return new BizException(TalentErrorCode.COACH_TURNS_INSUFFICIENT, MISSING_TRANSCRIPT);
    }

    private Map<String, Object> buildEvalInputForSession(CoachSessionRow session, List<Map<String, Object>> mongoTurns) {
        List<Map<String, Object>> turnsForAi = new ArrayList<>();
        for (Map<String, Object> t : mongoTurns) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("turnNo", t.get("turnNo"));
            item.put("interviewerText", JsonSupport.textOrDefault(t.get("text"), ""));
            item.put("candidateText", JsonSupport.textOrDefault(t.get("candidateText"), ""));
            item.put("candidateQuestion", t.get("candidateQuestion"));
            item.put("ruleTags", JsonSupport.toStringList(t.get("ruleTags")));
            turnsForAi.add(item);
        }

        Map<String, Object> scenarioSnapshot = JsonSupport.parseMap(session.scenarioSnapshotJson());
        scenarioSnapshot.remove("clientRequestKey");
        scenarioSnapshot.remove("lockedScoreRule");
        scenarioSnapshot.remove("scoreRuleVersion");
        if (!scenarioSnapshot.containsKey("scenarioName")) {
            scenarioSnapshot.put("scenarioName", scenarioSnapshot.getOrDefault("name", "对练场景"));
        }

        Map<String, Object> ruleConfigJsonMap = loadRawRuleConfig(session);
        int perSensitive = CoachRuleEngine.perHit(ruleConfigJsonMap, "sensitiveDeductionPerHit", 10);
        int perPromise = CoachRuleEngine.perHit(ruleConfigJsonMap, "promiseDeductionPerHit", 10);
        Map<String, Object> ruleMetrics = ruleEngine.computeRuleMetrics(mongoTurns, perSensitive, perPromise);
        ruleMetrics.put("sensitiveLexiconNote", "Java 确定性本地禁问正则 + 锁定 ATTRACTION 禁承诺正则统计");

        List<Map<String, Object>> expectedCheckpoints = JsonSupport.asListOfMaps(scenarioSnapshot.get("expectedCheckpoints"));
        List<Map<String, Object>> anchorItems = repo.findKbItems(session.companyId(), session.kbPackageId(),
                List.of("ANCHOR"), true);
        Map<String, Map<String, String>> anchorLevelsByDim = ruleEngine.buildAnchorLevelsByDimension(anchorItems);

        Set<String> itemCodes = new LinkedHashSet<>();
        for (Map<String, Object> cp : expectedCheckpoints) {
            String code = JsonSupport.textOrNull(cp.get("itemCode"));
            if (code != null && !code.isBlank()) {
                itemCodes.add(code);
            }
        }
        Map<String, Map<String, Object>> kbItemsByCode = new LinkedHashMap<>();
        for (Map<String, Object> kbItem : repo.findKbItemsByCode(session.companyId(), session.kbPackageId(),
                new ArrayList<>(itemCodes))) {
            kbItemsByCode.put(String.valueOf(kbItem.get("itemCode")), kbItem);
        }

        List<Map<String, Object>> rubricItems = ruleEngine.buildRubricItems(expectedCheckpoints, kbItemsByCode, anchorLevelsByDim);

        Map<String, Object> deductions = JsonSupport.asMap(ruleMetrics.get("dimensionDeductions"));
        int attractionDeduction = deductions.get(CoachConstants.DIM_ATTRACTION_COMPLIANCE) instanceof Number n
                ? n.intValue() : 0;
        String rawConfigJson = ruleConfigJsonMap.isEmpty() ? null : JsonSupport.toJson(ruleConfigJsonMap);
        Map<String, Object> ruleConfigSnapshot = ruleEngine.buildRuleConfigSnapshot(rawConfigJson, ruleMetrics, attractionDeduction);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("traceId", session.traceId() != null && !session.traceId().isBlank()
                ? session.traceId() : TraceContext.currentOrCreate());
        data.put("sessionId", session.id());
        data.put("kbPackageId", session.kbPackageId());
        data.put("turns", turnsForAi);
        data.put("scenarioSnapshot", scenarioSnapshot);
        data.put("rubricItems", rubricItems);
        data.put("ruleConfigSnapshot", ruleConfigSnapshot);
        data.put("ruleMetrics", ruleMetrics);
        return data;
    }

    private Map<String, Object> loadRawRuleConfig(CoachSessionRow session) {
        var snapshot = JsonSupport.parseMap(session.scenarioSnapshotJson());
        Map<String, Object> config;
        if (snapshot.get("lockedScoreRule") instanceof Map<?, ?> value) {
            config = JsonSupport.asMap(value);
        } else {
            String raw = session.ruleConfigId() == null ? null
                    : repo.findRuleConfigJson(session.companyId(), session.ruleConfigId());
            if (raw == null || raw.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "未找到会话锁定的评分方案");
            }
            config = JsonSupport.parseMap(raw);
        }
        if (!snapshot.containsKey("scoreRuleVersion")) {
            // Before v2 only numeric top-level rates affected the metrics. Preserve that
            // calculation on retry, without modifying the saved rule or consulting the latest one.
            config = new LinkedHashMap<>(config);
            for (String key : List.of("sensitiveDeductionPerHit", "promiseDeductionPerHit")) {
                int rate = config.get(key) instanceof Number n ? Math.max(0, Math.min(100, n.intValue())) : 10;
                config.put(key, rate);
            }
        }
        return RuleConfigValidator.coachFields(config);
    }

    // ------------------------------------------------------------------
    // POST /{id}/report-result
    // ------------------------------------------------------------------

    public Map<String, Object> applyReportResult(long sessionId, JsonNode body) {
        JsonNode safeBody = body != null && body.isObject() ? body : objectMapper.createObjectNode();
        String taskToken = safeBody.path("taskToken").asText("").trim();
        if (taskToken.isEmpty()) {
            return notApplied("TOKEN_MISSING");
        }
        CoachSessionRow session = repo.findSessionGlobal(sessionId);
        if (session == null) {
            return notApplied("SESSION_NOT_FOUND");
        }

        // 迟到/旧 token 或状态不匹配：幂等忽略，HTTP 200 code=0
        if (!CoachConstants.ST_GENERATING_REPORT.equals(session.status())
                || session.activeReportToken() == null
                || !session.activeReportToken().equals(taskToken)) {
            log.info("忽略迟到或状态不匹配的 COACH 报告回写 sessionId={} status={}", sessionId, session.status());
            return notApplied("STALE_OR_STATUS_MISMATCH");
        }

        if ("FAILED".equalsIgnoreCase(safeBody.path("status").asText("").trim())) {
            return failReport(session, taskToken,
                    sanitizeErrorMessage(safeBody.path("errorMessage").asText("报告生成失败，请稍后重试")));
        }
        try {
            if (!"DONE".equalsIgnoreCase(safeBody.path("status").asText("").trim())) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "status 须为 DONE 或 FAILED");
            }
            return saveCompletedReport(session, taskToken, safeBody);
        } catch (RuntimeException ex) {
            // The original validation error must still reach Hub. Only the active task can fail.
            failReport(session, taskToken, reportFailureMessage(ex, "报告校验或保存失败，请核对评分配置后重试"));
            throw ex;
        }
    }

    public void deliveryFailed(long sessionId, String taskToken) {
        recoverTask(sessionId, taskToken, "报告任务发送失败，请重试");
    }

    // Covers lost callbacks and process exits between reservation and publishing.
    // A timeout makes the task retryable, but never starts another paid job.
    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void recoverExpiredReports() {
        for (var task : repo.expiredReports()) {
            recoverTask(task.id(), task.taskToken(), "报告任务等待超时，请重试");
        }
    }

    private void recoverTask(long sessionId, String token, String reason) {
        try {
            CoachSessionRow session = repo.findSessionGlobal(sessionId);
            if (session != null && token != null && token.equals(session.activeReportToken())
                    && CoachConstants.ST_GENERATING_REPORT.equals(session.status())) {
                // Guard the UPDATE as well: a DONE callback can win after this read.
                failReport(session, token, reason);
            }
        } catch (RuntimeException error) {
            // Preserve the pending task for the next sweep if audit or storage is temporarily unavailable.
            log.error("报告任务恢复失败 sessionId={} exception={}", sessionId, error.getClass().getSimpleName());
        }
    }

    private Map<String, Object> failReport(CoachSessionRow session, String taskToken, String errorMessage) {
        long sessionId = session.id();
        Map<String, Object> result = transactionTemplate.execute(st -> {
            int updated = repo.updateReportResultFailed(sessionId, taskToken, errorMessage);
            if (updated != 1) {
                return notApplied("STALE_OR_STATUS_MISMATCH");
            }
            auditService.record(session.companyId(), null, "SYSTEM", "COACH_REPORT_FAILED",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "对练报告生成失败回写 sessionId=" + sessionId, null);
            Map<String, Object> ok = new LinkedHashMap<>();
            ok.put("applied", true);
            ok.put("id", sessionId);
            ok.put("status", CoachConstants.ST_REPORT_FAILED);
            ok.put("reportStatus", "FAILED");
            return ok;
        });
        return result != null ? result : notApplied("STALE_OR_STATUS_MISMATCH");
    }

    private Map<String, Object> saveCompletedReport(CoachSessionRow session, String taskToken, JsonNode safeBody) {
        long sessionId = session.id();
        Map<String, Object> reportObj = extractReportObject(safeBody);
        List<Map<String, Object>> dimensionScores = extractDimensionScores(safeBody, reportObj, session);
        BigDecimal recomputed = ruleEngine.computeOverallScore(dimensionScores);

        BigDecimal reported = null;
        JsonNode overallNode = safeBody.get("overallScore");
        if (overallNode != null && overallNode.isNumber()) {
            reported = overallNode.decimalValue();
        } else if (reportObj.get("overallScore") instanceof Number || reportObj.get("overallScore") instanceof String) {
            reported = ruleEngine.toBigDecimal(reportObj.get("overallScore"));
        }

        Map<String, Object> guardReport = new LinkedHashMap<>();
        JsonNode grNode = safeBody.get("guardReport");
        if (grNode != null && grNode.isObject()) {
            guardReport.putAll(objectMapper.convertValue(grNode, new TypeReference<Map<String, Object>>() {
            }));
        } else if (reportObj.get("guardReport") instanceof Map<?, ?> m) {
            guardReport.putAll(JsonSupport.asMap(m));
        }
        List<Object> warnings = new ArrayList<>();
        Object wObj = guardReport.get("warnings");
        if (wObj instanceof List<?> list) {
            warnings.addAll(list);
        }
        // These three fields are derived from this callback and the session's frozen rules only.
        guardReport.remove("overallScoreRecalculated");
        guardReport.remove("reportedOverallScore");
        guardReport.remove("recomputedOverallScore");
        if (reported == null || reported.subtract(recomputed).abs().compareTo(SCORE_TOLERANCE) > 0) {
            String warning = "overallScore 已由 Java 按 Σ(adjustedScore*weight)/Σ(weight) 重算覆盖：传入值 "
                    + (reported == null ? "缺失" : reported.toPlainString()) + "，重算值 " + recomputed.toPlainString();
            warnings.add(warning);
            guardReport.put("overallScoreRecalculated", true);
            guardReport.put("reportedOverallScore", reported);
            guardReport.put("recomputedOverallScore", recomputed);
        }
        guardReport.put("warnings", warnings);

        // 确保 report_json 平铺包含核心字段与固定边界文案
        putDefaultList(reportObj, "checkpoints");
        putDefaultList(reportObj, "missedCheckpoints");
        putDefaultList(reportObj, "strengths");
        putDefaultList(reportObj, "improvementSuggestions");
        if (!(reportObj.get("attractionFeedback") instanceof Map<?, ?>)) {
            reportObj.put("attractionFeedback", new LinkedHashMap<String, Object>());
        }
        reportObj.putIfAbsent("summary", "");
        reportObj.put("overallScore", recomputed);
        reportObj.put("dimensionScores", dimensionScores);
        reportObj.put("boundaryNotice", CoachConstants.BOUNDARY_NOTICE);

        Map<String, Object> inputMeta = buildEvalInputForSession(session, scoringTurns(session));
        Map<String, Object> ruleMetrics = JsonSupport.asMap(inputMeta.get("ruleMetrics"));
        if (reported != null) {
            ruleMetrics.put("reportedOverallScore", reported);
        }
        ruleMetrics.put("recomputedOverallScore", recomputed);

        String aiModel = truncate(firstNonBlank(textOrNull(safeBody.get("model")),
                textOrNull(reportObj.get("model")), CoachConstants.OFFLINE_MODEL), 64);
        String promptVersion = truncate(firstNonBlank(textOrNull(safeBody.get("promptVersion")),
                textOrNull(reportObj.get("promptVersion")), "AI-CCH-02:v1"), 64);
        String traceId = truncate(firstNonBlank(textOrNull(safeBody.get("traceId")), session.traceId(),
                TraceContext.currentOrCreate()), 64);

        String dsJson = JsonSupport.toJson(dimensionScores);
        String rmJson = JsonSupport.toJson(ruleMetrics);
        String rjJson = JsonSupport.toJson(reportObj);
        String grJson = JsonSupport.toJson(guardReport);

        Map<String, Object> result = transactionTemplate.execute(st -> {
            int updated = repo.updateReportResultDone(sessionId, taskToken, recomputed, dsJson, rmJson,
                    rjJson, grJson, aiModel, promptVersion, traceId);
            if (updated != 1) {
                return notApplied("STALE_OR_STATUS_MISMATCH");
            }
            auditService.record(session.companyId(), null, "SYSTEM", "COACH_REPORT_COMPLETED",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "对练报告生成完成 sessionId=" + sessionId + " overallScore=" + recomputed.toPlainString(), null);
            Map<String, Object> ok = new LinkedHashMap<>();
            ok.put("applied", true);
            ok.put("id", sessionId);
            ok.put("status", CoachConstants.ST_COMPLETED);
            ok.put("reportStatus", "DONE");
            ok.put("overallScore", recomputed);
            return ok;
        });
        return result != null ? result : notApplied("STALE_OR_STATUS_MISMATCH");
    }

    /**
     * 离线规则模式同步生成报告（status 已为 GENERATING_REPORT 且 token 匹配时落 COMPLETED/DONE）。
     */
    public boolean completeWithOfflineReport(long sessionId, String reportToken) {
        CoachSessionRow session = repo.findSessionGlobal(sessionId);
        if (!isCurrentReportTask(session, reportToken)) {
            return false;
        }
        try {
            return saveOfflineReport(session, reportToken);
        } catch (RuntimeException ex) {
            log.warn("离线报告生成失败 sessionId={} exception={}", sessionId, ex.getClass().getSimpleName());
            failReport(session, reportToken, reportFailureMessage(ex, "离线报告生成失败，请核对评分配置后重试"));
            return false;
        }
    }

    private boolean saveOfflineReport(CoachSessionRow session, String reportToken) {
        long sessionId = session.id();
        var turns = scoringTurns(session);
        Map<String, Object> input = buildEvalInputForSession(session, turns);
        Map<String, Object> report = offlineReportGenerator.generate(turns,
                JsonSupport.asListOfMaps(input.get("rubricItems")),
                JsonSupport.asMap(input.get("ruleConfigSnapshot")),
                attractionConcernsOf(session));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dimensionScores = (List<Map<String, Object>>) report.get("dimensionScores");
        BigDecimal overall = ruleEngine.computeOverallScore(dimensionScores);
        Map<String, Object> ruleMetrics = JsonSupport.asMap(input.get("ruleMetrics"));

        Map<String, Object> guard = new LinkedHashMap<>();
        if (report.get("guardReport") instanceof Map<?, ?> m) {
            guard.putAll(JsonSupport.asMap(m));
        }

        Boolean ok = transactionTemplate.execute(st -> {
            int updated = repo.updateReportResultDone(sessionId, reportToken, overall,
                    JsonSupport.toJson(dimensionScores), JsonSupport.toJson(ruleMetrics),
                    JsonSupport.toJson(report), JsonSupport.toJson(guard),
                    CoachConstants.OFFLINE_MODEL, CoachConstants.OFFLINE_PROMPT_VERSION,
                    session.traceId() != null ? session.traceId() : TraceContext.currentOrCreate());
            if (updated != 1) {
                return false;
            }
            auditService.record(session.companyId(), session.interviewerUserId(), "USER", "COACH_REPORT_COMPLETED",
                    "COACH_SESSION", String.valueOf(sessionId),
                    "离线规则模式生成对练报告 sessionId=" + sessionId + " overallScore=" + overall.toPlainString(), null);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> attractionConcernsOf(CoachSessionRow session) {
        Map<String, Object> persona = JsonSupport.parseMap(session.candidatePersonaSnapshotJson());
        return JsonSupport.asListOfMaps(persona.get("attractionConcerns"));
    }

    private Map<String, Object> extractReportObject(JsonNode body) {
        JsonNode r = body.get("report");
        if (r != null && r.isObject() && r.size() > 0) {
            return objectMapper.convertValue(r, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        }
        if (body.has("checkpoints") || body.has("summary")) {
            Map<String, Object> m = objectMapper.convertValue(body, new TypeReference<LinkedHashMap<String, Object>>() {
            });
            m.remove("taskToken");
            m.remove("status");
            m.remove("errorMessage");
            return m;
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "status=DONE 时 report 对象不能为空");
    }

    private List<Map<String, Object>> extractDimensionScores(JsonNode body, Map<String, Object> reportObj,
                                                             CoachSessionRow session) {
        List<Map<String, Object>> raw = new ArrayList<>();
        JsonNode dsNode = body.get("dimensionScores");
        if (dsNode != null && (!dsNode.isArray() || dsNode.isEmpty()
                || (reportObj.containsKey("dimensionScores")
                    && !objectMapper.valueToTree(reportObj.get("dimensionScores")).equals(dsNode)))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "评分维度为空或两处评分不一致");
        }
        if (dsNode != null) {
            raw = objectMapper.convertValue(dsNode, new TypeReference<List<Map<String, Object>>>() {
            });
        } else if (reportObj.get("dimensionScores") instanceof List<?> list) {
            raw = JsonSupport.asListOfMaps(list);
        }
        if (raw.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "status=DONE 时 dimensionScores 数组不能为空");
        }
        Map<String, Object> weights = JsonSupport.asMap(ruleEngine.buildRuleConfigSnapshot(
                JsonSupport.toJson(loadRawRuleConfig(session)), null, 0).get("weights"));

        List<Map<String, Object>> normalized = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        BigDecimal totalWeight = BigDecimal.ZERO;
        for (Map<String, Object> d : raw) {
            String dim = d == null ? null : JsonSupport.textOrNull(d.get("dimensionCode"));
            if (dim == null || !weights.containsKey(dim) || !seen.add(dim)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "评分维度缺失、未知或重复");
            }
            BigDecimal weight = scoreNumber(weights.get(dim), "配置权重");
            if (d.get("weight") != null && weight.compareTo(scoreNumber(d.get("weight"), "权重")) != 0) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "权重与会话锁定的评分方案不一致");
            }
            totalWeight = totalWeight.add(weight);
            Object rawValue = d.get("rawScore");
            Object adjustedValue = d.get("adjustedScore");
            BigDecimal rawScore = scoreNumber(rawValue != null ? rawValue : adjustedValue, "原始分");
            BigDecimal adjusted = adjustedValue == null ? rawScore : scoreNumber(adjustedValue, "调整分");
            if (adjusted.compareTo(rawScore) > 0) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "调整分不得超过原始分");
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dimensionCode", dim);
            item.put("dimensionName", JsonSupport.textOrDefault(d.get("dimensionName"),
                    CoachConstants.DIMENSION_NAMES.getOrDefault(dim, dim)));
            item.put("weight", weight);
            item.put("rawScore", rawScore);
            item.put("adjustedScore", adjusted);
            normalized.add(item);
        }
        if (!seen.equals(weights.keySet())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "未完整返回会话锁定的评分维度");
        }
        if (totalWeight.signum() <= 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "评分维度权重之和必须大于零");
        }
        return normalized;
    }

    private static BigDecimal scoreNumber(Object value, String field) {
        try {
            BigDecimal number = new BigDecimal(String.valueOf(value).trim());
            if (number.signum() >= 0 && number.compareTo(BigDecimal.valueOf(100)) <= 0) {
                return number;
            }
        } catch (NumberFormatException ignored) {
            // 非数字与越界值使用相同的业务错误码。
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, field + "必须为 0 到 100 之间的数字");
    }

    private Map<String, Object> notApplied(String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("applied", false);
        m.put("reason", reason);
        return m;
    }

    private static String sanitizeErrorMessage(String raw) {
        String s = (raw == null || raw.isBlank() ? "AI 报告生成失败，请点击重新生成或返回继续对练" : raw)
                .replaceAll("[\\r\\n\\t]+", " ").trim();
        return truncate(s, 480);
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }

    private static String firstNonBlank(String... vals) {
        for (String s : vals) {
            if (s != null && !s.isBlank()) {
                return s.trim();
            }
        }
        return null;
    }

    private static String textOrNull(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof JsonNode n) {
            return n.isNull() ? null : (n.isTextual() ? n.asText() : n.toString());
        }
        return String.valueOf(o);
    }

    private static void putDefaultList(Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof List<?>)) {
            map.put(key, new ArrayList<>());
        }
    }
}
