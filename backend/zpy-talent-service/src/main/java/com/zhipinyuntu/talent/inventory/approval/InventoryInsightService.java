package com.zhipinyuntu.talent.inventory.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.config.TalentProperties;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import com.zhipinyuntu.talent.inventory.approval.InventoryInsightRepository.InsightBatch;
import com.zhipinyuntu.talent.inventory.approval.InventoryInsightRepository.IssueBrief;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.afterCommit;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.asList;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.asMap;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.doubleValue;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.intValue;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.longValue;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.parseMap;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.sha256Hex;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.str;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.timestampText;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.toJson;

/**
 * 盘点三分类 AI 洞察服务（数据事实 / 分析线索 / 待核实事项）。
 * 只读写批次统计与 ai_insight_json 等洞察列，绝不读写正式评价或校准草稿。
 */
@Service
public class InventoryInsightService {

    private static final String TOPIC_INSIGHT_REQUESTED = "zpy.talent.insight.requested";
    private static final String EVENT_INSIGHT_REQUESTED = "talent.insight.requested";

    private final InventoryInsightRepository repository;
    private final TalentAccessGuard guard;
    private final TalentProperties properties;
    private final EventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public InventoryInsightService(InventoryInsightRepository repository,
                                   TalentAccessGuard guard,
                                   TalentProperties properties,
                                   EventPublisher eventPublisher,
                                   ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> generate(long batchId, Map<String, Object> rawBody) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_CALIBRATE);
        InsightBatch batch = repository.findBatch(ctx.companyId(), batchId)
                .orElseThrow(() -> new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND));
        checkBatchScope(ctx, batch.scopeOrgId());

        if (properties.isOfflineRuleMode()) {
            FactsBundle fb = buildFacts(batch);
            Map<String, Object> guardReport = new LinkedHashMap<>();
            guardReport.put("droppedClues", 0);
            guardReport.put("retried", false);
            guardReport.put("warnings", List.of());
            guardReport.put("visitedNodes", List.of("offline_rule_template"));

            List<Map<String, Object>> clues = new ArrayList<>();
            clues.add(clue("绩效与高潜结构线索",
                    "当前高潜占比为 " + valueTextOf(fb.factCatalog, "f_high_potential_pct")
                            + "，S+A 绩效占比为 " + valueTextOf(fb.factCatalog, "f_perf_above_a_pct")
                            + "，建议结合校准会讨论等级分布是否合理（规则线索，未经核实）。",
                    "基于绩效分布与高潜占比的确定性规则交叉观察",
                    List.of("f_high_potential_pct", "f_perf_above_a_pct")));
            clues.add(clue("关键岗位后备覆盖线索",
                    "关键岗位共 " + longFact(fb.dataFacts, "keyPositionCount")
                            + " 个，其中无后备关键岗位 " + longFact(fb.dataFacts, "noSuccessorCount")
                            + " 个，建议核实后备名单是否已完成线下沟通确认。",
                    "基于关键岗位总数与无后备岗位数的确定性比对",
                    List.of("f_key_positions", "f_no_successor")));

            List<Map<String, Object>> pendingVerification = new ArrayList<>();
            for (Map<String, Object> base : fb.baselinePendingItems) {
                String pid = str(base.get("pendingItemId"));
                String label = str(base.get("label"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("pendingItemId", pid);
                item.put("questionToVerify", defaultQuestion(label, str(base.get("detail"))));
                pendingVerification.add(item);
            }

            Map<String, Object> aiInsight = new LinkedHashMap<>();
            aiInsight.put("factsSummary", fb.summaryText);
            aiInsight.put("summarySource", "RULE_TEMPLATE");
            aiInsight.put("analysisClues", clues);
            aiInsight.put("pendingVerification", pendingVerification);
            aiInsight.put("guardReport", guardReport);
            aiInsight.put("model", "OFFLINE_RULE_ENGINE");
            aiInsight.put("promptVersion", "RULE-TEMPLATE-v1");

            repository.saveOfflineInsight(batchId, toJson(objectMapper, aiInsight), toJson(objectMapper, guardReport));
            return new LinkedHashMap<>(Map.of("insightStatus", "DONE"));
        }

        String taskToken = UUID.randomUUID().toString();
        repository.markInsightPending(batchId, taskToken);
        String dataHash = str(batch.dataHash()) == null ? "" : batch.dataHash();
        afterCommit(() -> {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("batchId", batchId);
            payload.put("taskToken", taskToken);
            payload.put("dataHash", dataHash);
            eventPublisher.publish(TOPIC_INSIGHT_REQUESTED, EVENT_INSIGHT_REQUESTED, payload);
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("insightStatus", "PENDING");
        out.put("taskToken", taskToken);
        return out;
    }

    public Map<String, Object> insightInput(long batchId) {
        InsightBatch batch = repository.findBatch(batchId)
                .orElseThrow(() -> new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND));
        FactsBundle fb = buildFacts(batch);

        Map<String, Object> factsSnapshot = new LinkedHashMap<>();
        factsSnapshot.put("factCatalog", fb.factCatalog);
        factsSnapshot.put("summaryText", fb.summaryText);

        int ruleVersion = 1;
        if (batch.activeRuleConfigId() != null) {
            Integer v = repository.findRuleConfigVersion(batch.activeRuleConfigId()).orElse(1);
            ruleVersion = v == null || v <= 0 ? 1 : v;
        }
        String dataHash = str(batch.dataHash()) != null ? batch.dataHash() : sha256Hex(fb.summaryText);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("traceId", TraceContext.currentOrCreate());
        out.put("batchId", batchId);
        out.put("dataHash", dataHash);
        out.put("ruleConfigVersion", ruleVersion);
        out.put("factsSnapshot", factsSnapshot);
        out.put("baselinePendingItems", fb.baselinePendingItems);
        return out;
    }

    @Transactional
    public Map<String, Object> insightResult(long batchId, Map<String, Object> rawBody) {
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        String taskToken = str(body.get("taskToken"));
        String status = str(body.get("status"));
        String dataHash = str(body.get("dataHash"));

        InsightBatch batch = repository.findBatchForUpdate(batchId)
                .orElseThrow(() -> new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND));

        // 令牌双校验：迟到/串批回调绝不覆盖新结果
        if (taskToken == null || batch.activeInsightToken() == null || !taskToken.equals(batch.activeInsightToken())) {
            return new LinkedHashMap<>(Map.of("applied", false));
        }

        if ("DONE".equalsIgnoreCase(status)) {
            // dataHash 为空（兼容未传）或与当前批次 data_hash 相等才允许覆盖
            if (dataHash != null && !dataHash.equals(batch.dataHash())) {
                return new LinkedHashMap<>(Map.of("applied", false));
            }
            Object aiRaw = body.get("aiInsight");
            Map<String, Object> aiMap = asMap(aiRaw);
            String aiJson = toJson(objectMapper, aiRaw == null ? aiMap : aiRaw);
            Object guardObj = body.get("guardReport") != null ? body.get("guardReport") : aiMap.get("guardReport");
            String guardJson = guardObj == null ? null : toJson(objectMapper, guardObj);
            repository.applyInsightDone(batchId, aiJson, guardJson);
            return new LinkedHashMap<>(Map.of("applied", true));
        }

        if ("FAILED".equalsIgnoreCase(status)) {
            repository.applyInsightFailed(batchId);
            return new LinkedHashMap<>(Map.of("applied", true));
        }

        return new LinkedHashMap<>(Map.of("applied", false));
    }

    public Map<String, Object> getInsights(long batchId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        InsightBatch batch = repository.findBatch(ctx.companyId(), batchId)
                .orElseThrow(() -> new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND));
        checkBatchScope(ctx, batch.scopeOrgId());

        FactsBundle fb = buildFacts(batch);
        Map<String, Object> ai = parseMap(objectMapper, batch.aiInsightJson());

        Map<String, IssueBrief> issueByPid = new HashMap<>();
        for (IssueBrief issue : fb.issues) {
            issueByPid.put("issue_" + issue.id(), issue);
        }
        Map<String, Map<String, Object>> baselineByPid = new HashMap<>();
        for (Map<String, Object> base : fb.baselinePendingItems) {
            baselineByPid.put(str(base.get("pendingItemId")), base);
        }

        List<Map<String, Object>> pendingVerification = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object rawItem : asList(ai.get("pendingVerification"))) {
            Map<String, Object> item = asMap(rawItem);
            String pid = str(item.get("pendingItemId"));
            if (pid == null || seen.contains(pid)) {
                continue;
            }
            seen.add(pid);
            pendingVerification.add(mergePending(pid, str(item.get("questionToVerify")), issueByPid, baselineByPid));
        }
        // AI 未生成或遗漏基线项时，用规则基线补齐默认核实问题，保证非空数组
        for (Map<String, Object> base : fb.baselinePendingItems) {
            String pid = str(base.get("pendingItemId"));
            if (pid != null && !seen.contains(pid)) {
                seen.add(pid);
                pendingVerification.add(mergePending(pid, null, issueByPid, baselineByPid));
            }
        }

        Object clues = ai.get("analysisClues");
        Object guardReport = batch.aiGuardReportJson() != null && !batch.aiGuardReportJson().isBlank()
                ? parseMap(objectMapper, batch.aiGuardReportJson())
                : ai.get("guardReport");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("insightStatus", str(batch.insightStatus()) == null ? "NONE" : batch.insightStatus());
        out.put("dataFacts", fb.dataFacts);
        out.put("factsSummaryText", ai.get("factsSummary"));
        out.put("summarySource", ai.get("summarySource") == null ? "RULE_TEMPLATE" : ai.get("summarySource"));
        out.put("analysisClues", clues instanceof List<?> ? clues : List.of());
        out.put("pendingVerification", pendingVerification);
        out.put("guardReport", guardReport);
        out.put("generatedAt", timestampText(batch.updatedAt()));
        out.put("model", ai.get("model"));
        return out;
    }

    private Map<String, Object> mergePending(String pid, String question,
                                             Map<String, IssueBrief> issueByPid,
                                             Map<String, Map<String, Object>> baselineByPid) {
        IssueBrief issue = issueByPid.get(pid);
        Map<String, Object> base = baselineByPid.get(pid);
        String label;
        String status;
        String detailForQuestion;
        if (issue != null) {
            label = str(issue.detail()) != null ? issue.detail() : strOr(issue.ruleCode(), pid);
            status = strOr(issue.status(), "OPEN");
            detailForQuestion = issue.detail();
        } else if (base != null) {
            label = strOr(str(base.get("label")), pid);
            status = "OPEN";
            detailForQuestion = str(base.get("detail"));
        } else {
            label = pid;
            status = "OPEN";
            detailForQuestion = label;
        }
        String q = question != null ? question : defaultQuestion(label, detailForQuestion);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pendingItemId", pid);
        m.put("label", label);
        m.put("questionToVerify", q);
        m.put("status", status);
        return m;
    }

    private String defaultQuestion(String label, String detail) {
        String subject = str(label) != null ? label : str(detail);
        if (subject == null) {
            subject = "该盘点异常事项";
        }
        return "请部门负责人核实「" + subject + "」的实际业务情况与线下确认结论，并补充说明依据。";
    }

    private FactsBundle buildFacts(InsightBatch batch) {
        Map<String, Object> stats = parseMap(objectMapper, batch.statsSnapshotJson());
        List<IssueBrief> issues = repository.findInsightIssues(batch.id(), batch.currentRevision());
        if (issues == null) {
            issues = List.of();
        }

        long openBlocker = issues.stream().filter(i -> "OPEN".equals(i.status()) && "BLOCKER".equals(i.severity())).count();
        long openWarning = issues.stream().filter(i -> "OPEN".equals(i.status()) && "WARNING".equals(i.severity())).count();
        long openTotal = issues.stream().filter(i -> "OPEN".equals(i.status())).count();

        Integer headcountObj = intValue(stats.get("headcount"), null);
        long headcount = headcountObj != null ? headcountObj : repository.countEmployeeRows(batch.id(), batch.currentRevision());

        List<Object> potDist = asList(stats.get("potentialDist"));
        Map<String, Object> highPotItem = findDistItem(potDist, "HIGH", "高潜");
        double hpPct = doubleValue(highPotItem.get("pct"), 0.0);
        long hpNum = longValue(highPotItem.get("numerator"), longValue(highPotItem.get("count"), 0L));
        Long hpDen = longValue(highPotItem.get("denominator"), null);
        String hpValueText = ratioText(hpPct, hpNum, hpDen);

        List<Object> perfDist = asList(stats.get("perfDist"));
        long saNum = 0L;
        double saPctSum = 0.0;
        Long perfDen = intValue(stats.get("validPerfDenominator"), null) == null
                ? null : longValue(stats.get("validPerfDenominator"), null);
        for (Object o : perfDist) {
            Map<String, Object> item = asMap(o);
            String key = str(item.get("key"));
            if (key != null && ("S".equalsIgnoreCase(key) || "A".equalsIgnoreCase(key))) {
                saNum += longValue(item.get("numerator"), longValue(item.get("count"), 0L));
                saPctSum += doubleValue(item.get("pct"), 0.0);
            }
            if (perfDen == null) {
                perfDen = longValue(item.get("denominator"), null);
            }
        }
        double saPct = perfDen != null && perfDen > 0 ? round1(saNum * 100.0 / perfDen) : round1(saPctSum);
        String saValueText = ratioText(saPct, saNum, perfDen);

        Map<String, Object> succession = asMap(stats.get("succession"));
        Map<String, Object> succSummary = asMap(succession.get("summary"));
        long keyPositions = longValue(succSummary.get("keyPositionCount"), longValue(stats.get("keyPositionCount"), 0L));
        long noSuccessor = longValue(succSummary.get("noSuccessorCount"), longValue(stats.get("noSuccessorCount"), 0L));

        List<Map<String, Object>> factCatalog = new ArrayList<>();
        factCatalog.add(fact("f_headcount", "盘点总人数", headcount + " 人", (double) headcount));
        factCatalog.add(fact("f_high_potential_pct", "高潜占比", hpValueText, round1(hpPct)));
        factCatalog.add(fact("f_perf_above_a_pct", "S+A 绩效占比", saValueText, saPct));
        factCatalog.add(fact("f_key_positions", "关键岗位数", keyPositions + " 个", (double) keyPositions));
        factCatalog.add(fact("f_no_successor", "无后备关键岗位数", noSuccessor + " 个", (double) noSuccessor));
        factCatalog.add(fact("f_open_issues", "OPEN 问题数", openTotal + " 个", (double) openTotal));
        factCatalog.add(fact("f_blocker_issues", "未解决阻断问题数", openBlocker + " 个", (double) openBlocker));
        factCatalog.add(fact("f_warning_issues", "未确认提示问题数", openWarning + " 个", (double) openWarning));

        int extraFacts = 0;
        for (IssueBrief issue : issues) {
            if (extraFacts >= 20) {
                break;
            }
            Double numeric = issue.metricValue() != null ? issue.metricValue()
                    : (issue.rowIndex() != null ? issue.rowIndex().doubleValue() : (double) issue.id());
            String valueText = str(issue.detail()) != null ? truncate(issue.detail(), 120) : "异常项 #" + issue.id();
            factCatalog.add(fact("issue_" + issue.id(),
                    "规则 " + strOr(issue.ruleCode(), "盘点") + " 异常项", valueText, numeric));
            extraFacts++;
        }

        String summaryText = "本批次盘点底表总人数为 " + headcount + " 人；高潜占比为 " + hpValueText
                + "，S+A 绩效占比为 " + saValueText + "。关键岗位共 " + keyPositions + " 个，其中无后备关键岗位 "
                + noSuccessor + " 个。当前 OPEN 状态规则问题共 " + openTotal + " 个（阻断 " + openBlocker
                + " 个、未确认提示 " + openWarning + " 个）。以上为确定性数据事实汇总，不构成对员工个人的评价结论。";

        Map<String, Object> dataFacts = new LinkedHashMap<>();
        dataFacts.put("headcount", headcount);
        dataFacts.put("highPotentialPct", round1(hpPct));
        dataFacts.put("perfAboveAPct", saPct);
        dataFacts.put("keyPositionCount", keyPositions);
        dataFacts.put("noSuccessorCount", noSuccessor);
        dataFacts.put("openIssueCount", openTotal);
        dataFacts.put("openBlockerCount", openBlocker);
        dataFacts.put("openWarningCount", openWarning);

        List<Map<String, Object>> baseline = new ArrayList<>();
        int limit = Math.min(50, issues.size());
        for (int i = 0; i < limit; i++) {
            IssueBrief issue = issues.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("pendingItemId", "issue_" + issue.id());
            String detail = strOr(issue.detail(), "待核实异常事项");
            item.put("label", truncate(detail, 60));
            item.put("bizKey", issue.bizKey());
            item.put("detail", detail);
            baseline.add(item);
        }
        if (baseline.isEmpty()) {
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("pendingItemId", "baseline_review_scope");
            sample.put("label", "关键岗位后备范围复核");
            sample.put("bizKey", null);
            sample.put("detail", "建议复核关键岗位后备名单是否已线下确认");
            baseline.add(sample);
        }

        return new FactsBundle(factCatalog, summaryText, dataFacts, baseline, issues);
    }

    private Map<String, Object> findDistItem(List<Object> dist, String key, String labelKeyword) {
        for (Object o : dist) {
            Map<String, Object> item = asMap(o);
            String k = str(item.get("key"));
            if (key.equalsIgnoreCase(k)) {
                return item;
            }
        }
        for (Object o : dist) {
            Map<String, Object> item = asMap(o);
            String label = str(item.get("label"));
            if (label != null && label.contains(labelKeyword)) {
                return item;
            }
        }
        return Map.of();
    }

    private String ratioText(double pct, long numerator, Long denominator) {
        String pctStr = String.format(Locale.ROOT, "%.1f%%", round1(pct));
        if (denominator != null && denominator > 0) {
            return pctStr + " (" + numerator + "/" + denominator + ")";
        }
        return pctStr;
    }

    private Map<String, Object> fact(String factId, String label, String valueText, Double numericValue) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("factId", factId);
        m.put("label", label);
        m.put("valueText", valueText);
        m.put("numericValue", numericValue == null ? 0.0 : numericValue);
        return m;
    }

    private Map<String, Object> clue(String title, String detail, String inferenceBasis, List<String> factRefs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("detail", detail);
        m.put("inferenceBasis", inferenceBasis);
        m.put("factRefs", factRefs);
        return m;
    }

    private String valueTextOf(List<Map<String, Object>> catalog, String factId) {
        for (Map<String, Object> f : catalog) {
            if (factId.equals(f.get("factId"))) {
                return str(f.get("valueText"));
            }
        }
        return "0";
    }

    private long longFact(Map<String, Object> dataFacts, String key) {
        Long v = longValue(dataFacts.get(key), 0L);
        return v == null ? 0L : v;
    }

    private double round1(double v) {
        return BigDecimal.valueOf(v).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }

    private static String strOr(String s, String fallback) {
        return s == null ? fallback : s;
    }

    private void checkBatchScope(TalentContext ctx, Long scopeOrgId) {
        if (!ctx.allCompanyScope() && (scopeOrgId == null || !ctx.canAccessOrg(scopeOrgId))) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
    }

    private record FactsBundle(
            List<Map<String, Object>> factCatalog,
            String summaryText,
            Map<String, Object> dataFacts,
            List<Map<String, Object>> baselinePendingItems,
            List<IssueBrief> issues) {
    }
}
