package com.zhipinyuntu.talent.coach.service;

import com.zhipinyuntu.talent.coach.JsonSupport;
import com.zhipinyuntu.talent.coach.domain.CoachSessionRow;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Coach 单测共用测试夹具（纯内存虚构数据，不连任何外部服务）。
 */
public final class CoachTestFixtures {

    private CoachTestFixtures() {
    }

    public static CoachSessionRow session(long id, String status, String reportStatus, int turnCount,
                                          long version, String activeToken) {
        return new CoachSessionRow(
                id, 1L, 100L, 5L, 10L, 20L,
                "TEMPLATE", publicResumeJson(),
                7L, 8L, scenarioSnapshotJson(), personaSnapshotJson(),
                "FREE", status, turnCount, reportStatus, activeToken,
                null, null, null, null, null,
                null, null, "trace-test-001", null,
                null, null, version, OffsetDateTime.now(), OffsetDateTime.now());
    }

    public static CoachSessionRow copyWithState(CoachSessionRow base, String status, String reportStatus,
                                                Integer turnCount, Long version, String token) {
        return new CoachSessionRow(
                base.id(), base.companyId(), base.interviewerUserId(), base.orgId(), base.scenarioId(), base.candidateProfileId(),
                base.resumeSource(), base.resumeSnapshotJson(),
                base.kbPackageId(), base.ruleConfigId(), base.scenarioSnapshotJson(), base.candidatePersonaSnapshotJson(),
                base.mode(), status != null ? status : base.status(),
                turnCount != null ? turnCount : base.turnCount(),
                reportStatus != null ? reportStatus : base.reportStatus(),
                token != null ? token : base.activeReportToken(),
                base.overallScore(), base.dimensionScoresJson(), base.ruleMetricsJson(), base.reportJson(), base.guardReportJson(),
                base.aiModel(), base.promptVersion(), base.traceId(), base.errorMessage(),
                base.startedAt(), base.completedAt(),
                version != null ? version : base.version(), base.createdAt(), base.updatedAt());
    }

    public static CoachSessionRow withReportFields(CoachSessionRow base, BigDecimal overall, String dimensionScoresJson,
                                                   String reportJson, String ruleMetricsJson, String guardReportJson,
                                                   String model) {
        return new CoachSessionRow(
                base.id(), base.companyId(), base.interviewerUserId(), base.orgId(), base.scenarioId(), base.candidateProfileId(),
                base.resumeSource(), base.resumeSnapshotJson(),
                base.kbPackageId(), base.ruleConfigId(), base.scenarioSnapshotJson(), base.candidatePersonaSnapshotJson(),
                base.mode(), base.status(), base.turnCount(), base.reportStatus(), base.activeReportToken(),
                overall, dimensionScoresJson, ruleMetricsJson, reportJson, guardReportJson,
                model, "AI-CCH-02:v1", base.traceId(), base.errorMessage(),
                base.startedAt(), base.completedAt(), base.version(), base.createdAt(), base.updatedAt());
    }

    public static String publicResumeJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("candidateCode", "C-01");
        m.put("candidateLabel", "候选人 C-01");
        m.put("educations", List.of(Map.of("school", "某财经大学", "major", "金融学", "degree", "硕士")));
        m.put("experiences", List.of(Map.of("company", "某券商投行部", "title", "实习生",
                "description", "参与 IPO 尽调资料整理与底稿编制")));
        m.put("projects", List.of(Map.of("name", "制造企业 IPO 供应商核查", "role", "成员",
                "description", "协助整理核查底稿与访谈纪要")));
        m.put("skills", List.of("财务分析", "Excel"));
        m.put("summary", "做事细致踏实");
        return JsonSupport.toJson(m);
    }

    public static String scenarioSnapshotJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("scenarioId", 10L);
        m.put("code", "SC_STAR_IB");
        m.put("name", "投行承做行为面试与 STAR 深挖");
        m.put("scenarioName", "投行承做行为面试与 STAR 深挖");
        m.put("jobFamily", "投行");
        m.put("positionTitle", "投行承做岗");
        m.put("scenarioType", "STAR_BEHAVIOR");
        m.put("candidateStyle", "CONCISE");
        m.put("maxTurns", 24);
        m.put("expectedCheckpoints", List.of(
                Map.of("checkpointCode", "CP1", "dimensionCode", "COVERAGE", "label", "核心项目覆盖", "itemCode", "CP_IB_DD"),
                Map.of("checkpointCode", "CP2", "dimensionCode", "STAR_PROBE", "label", "个人行动深挖", "itemCode", "ANCHOR-ACTION-01")));
        return JsonSupport.toJson(m);
    }

    public static String personaSnapshotJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", "候选人 C-01");
        m.put("code", "CAND_IB_01");
        m.put("jobFamily", "投行");
        m.put("persona", "表达简洁保守");
        m.put("publicFacts", List.of(Map.of("factKey", "PUB_1", "text", "曾在券商投行部实习参与 IPO 支持")));
        m.put("hiddenLayers", hiddenLayers());
        m.put("attractionConcerns", List.of(Map.of("concernCode", "C1", "questionHint", "团队对新人的培养带教机制是怎样的？")));
        return JsonSupport.toJson(m);
    }

    public static List<Map<String, Object>> hiddenLayers() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(layer("F_S", "S_BACKGROUND", "当时参与某高端制造企业科创板 IPO 项目，报告期营收约 6 亿元，我在第三个月接手供应商核查模块。"));
        list.add(layer("F_T", "T_GOAL", "任务是在两周内核完 42 家主要供应商关联关系与交易真实性，不能影响问询回复节点。"));
        list.add(layer("F_A", "A_PERSONAL_ACTION", "我个人设计了访谈提纲与筛查清单，筛出异常供应商并独立带队做了 5 场补充访谈与流水交叉比对。"));
        list.add(layer("F_R", "R_QUANTIFIED_RESULT", "最终模块提前 3 天完成核查，剔除交易占比合计约 4.6%，底稿一次性通过质控复核。"));
        return list;
    }

    public static Map<String, Object> layer(String key, String tag, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("factKey", key);
        m.put("triggerTags", List.of(tag));
        m.put("layerText", text);
        return m;
    }

    public static Map<String, Object> mongoDoc(long sessionId, int turnCount, List<Map<String, Object>> turns,
                                               List<String> unlockedKeys, List<String> revealedKeys) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("_id", String.valueOf(sessionId));
        doc.put("sessionId", sessionId);
        doc.put("turnCount", turnCount);
        doc.put("turns", new ArrayList<>(turns));
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> t : turns) {
            ids.add(String.valueOf(t.get("clientTurnId")));
        }
        doc.put("clientTurnIds", ids);
        Map<String, Object> ps = new LinkedHashMap<>();
        ps.put("unlockedFactKeys", new ArrayList<>(unlockedKeys));
        ps.put("revealedFactKeys", new ArrayList<>(revealedKeys));
        doc.put("personaState", ps);
        return doc;
    }

    public static Map<String, Object> turn(int turnNo, String clientTurnId, String text, String candidateText,
                                           List<String> usedFactKeys, List<String> ruleTags) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("turnNo", turnNo);
        t.put("sessionId", 100L);
        t.put("clientTurnId", clientTurnId);
        t.put("channel", "TEXT");
        t.put("text", text);
        t.put("rawAsrText", null);
        t.put("asrCorrected", false);
        t.put("audioKey", null);
        t.put("audioOrigin", "TEXT");
        t.put("candidateText", candidateText);
        t.put("candidateQuestion", null);
        t.put("ttsAvailable", candidateText != null && !candidateText.isBlank());
        t.put("usedFactKeys", new ArrayList<>(usedFactKeys));
        t.put("ruleTags", new ArrayList<>(ruleTags));
        t.put("starStageHits", List.of());
        t.put("complianceHits", List.of());
        t.put("occurredAt", OffsetDateTime.now().toString());
        t.put("responseSource", "LLM");
        return t;
    }

    public static byte[] wavBytes(long durationMs) {
        int sampleRate = 16000;
        int byteRate = sampleRate * 2;
        long dataSizeLong = Math.max(2, (byteRate * durationMs) / 1000L);
        int dataSize = (int) (dataSizeLong % 2 == 0 ? dataSizeLong : dataSizeLong + 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream(44 + dataSize);
        writeAscii(out, "RIFF");
        writeLeInt(out, 36 + dataSize);
        writeAscii(out, "WAVE");
        writeAscii(out, "fmt ");
        writeLeInt(out, 16);
        writeLeShort(out, 1);
        writeLeShort(out, 1);
        writeLeInt(out, sampleRate);
        writeLeInt(out, byteRate);
        writeLeShort(out, 2);
        writeLeShort(out, 16);
        writeAscii(out, "data");
        writeLeInt(out, dataSize);
        out.write(new byte[dataSize], 0, dataSize);
        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        out.write(s.getBytes(StandardCharsets.US_ASCII), 0, s.length());
    }

    private static void writeLeInt(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void writeLeShort(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    public static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }
}
