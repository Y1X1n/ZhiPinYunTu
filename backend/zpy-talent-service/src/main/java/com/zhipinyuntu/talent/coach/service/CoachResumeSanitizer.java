package com.zhipinyuntu.talent.coach.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.JsonSupport;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * 对练简历白名单脱敏与候选人分层剧本结构校验。
 *
 * <p>白名单仅保留教育/经历/项目/技能/自我评价摘要等字段；姓名替换为「候选人 X」代号，
 * 手机号/邮箱/身份证模式掩码，性别/年龄/出生日期/婚育/民族/户籍/照片等字段一律剔除。</p>
 */
@Component
public class CoachResumeSanitizer {

    private static final Pattern PHONE_PATTERN = Pattern.compile("1[3-9]\\d{9}");
    private static final Pattern LONG_DIGITS_PATTERN = Pattern.compile("\\b\\d{11}\\b");
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("\\b\\d{17}[\\dXx]\\b");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private static final String[] EDU_KEYS = {"school", "major", "degree", "startDate", "endDate"};
    private static final String[] EXP_KEYS = {"company", "title", "startDate", "endDate", "description"};
    private static final String[] PROJ_KEYS = {"name", "role", "startDate", "endDate", "description"};

    /** 生成候选人代号，如 C-4821。 */
    public String newCandidateCode() {
        return "C-" + ThreadLocalRandom.current().nextInt(1000, 10000);
    }

    /**
     * 白名单脱敏简历快照。兼容 AI `/resume/parse` 的 `parsed`（basic/educations/...）与用户自定义结构。
     */
    public Map<String, Object> sanitizeResume(Object rawResume, String candidateLabel, String candidateCode) {
        Map<String, Object> raw = JsonSupport.asMap(rawResume);
        Map<String, Object> basic = JsonSupport.asMap(raw.get("basic"));
        String realName = firstNonBlank(text(basic.get("name")), text(raw.get("realName")), text(raw.get("name")));
        String label = firstNonBlank(candidateLabel,
                realName != null ? "候选人 " + candidateCode : text(raw.get("candidateLabel")),
                candidateCode != null ? "候选人 " + candidateCode : "候选人 C-001");
        String code = firstNonBlank(candidateCode, text(raw.get("candidateCode")), label.replace("候选人", "").trim());

        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("candidateCode", code);
        clean.put("candidateLabel", label);

        Object eduRaw = raw.get("educations") != null ? raw.get("educations") : raw.get("education");
        List<Map<String, Object>> educations = whitelistItems(eduRaw, EDU_KEYS, realName, label);
        clean.put("educations", educations);
        clean.put("education", educations);

        List<Map<String, Object>> experiences = new ArrayList<>();
        for (Map<String, Object> item : JsonSupport.asListOfMaps(raw.get("experiences"))) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("company", cleanText(item.get("company"), realName, label, 120));
            Object titleVal = item.get("title") != null ? item.get("title") : item.get("position");
            e.put("title", cleanText(titleVal, realName, label, 120));
            e.put("startDate", cleanText(item.get("startDate"), realName, label, 40));
            e.put("endDate", cleanText(item.get("endDate"), realName, label, 40));
            e.put("description", cleanText(item.get("description"), realName, label, 1500));
            if (hasAnyNonBlank(e)) {
                experiences.add(e);
            }
        }
        clean.put("experiences", experiences);

        List<Map<String, Object>> projects = whitelistItems(raw.get("projects"), PROJ_KEYS, realName, label);
        clean.put("projects", projects);

        List<String> skills = new ArrayList<>();
        for (String s : JsonSupport.toStringList(raw.get("skills"))) {
            String cleaned = cleanText(s, realName, label, 60);
            if (cleaned != null && !cleaned.isEmpty()) {
                skills.add(cleaned);
            }
        }
        clean.put("skills", skills);

        Object summaryRaw = raw.get("summary") != null ? raw.get("summary") : raw.get("selfEvaluation");
        if (summaryRaw == null) {
            summaryRaw = raw.get("workSummary");
        }
        String summary = cleanText(summaryRaw, realName, label, 1500);
        clean.put("summary", summary == null ? "" : summary);

        Map<String, Object> intentRaw = JsonSupport.asMap(raw.get("intent"));
        String expectedCategory = cleanText(raw.get("jobFamily") != null ? raw.get("jobFamily")
                : intentRaw.get("expectedCategory"), realName, label, 40);
        if (expectedCategory != null && !expectedCategory.isBlank()) {
            Map<String, Object> intent = new LinkedHashMap<>();
            intent.put("expectedCategory", expectedCategory);
            clean.put("intent", intent);
        }
        return clean;
    }

    /** 从脱敏简历摘要生成 3–5 条公开事实（仅使用公开简历文本，不编造隐藏细节）。 */
    public List<Map<String, Object>> buildPublicFactsFromResume(Map<String, Object> sanitizedResume) {
        List<Map<String, Object>> facts = new ArrayList<>();
        List<Map<String, Object>> edus = JsonSupport.asListOfMaps(sanitizedResume.get("educations"));
        for (Map<String, Object> edu : edus) {
            if (facts.size() >= 4) {
                break;
            }
            String line = joinNonBlank(" · ",
                    JsonSupport.textOrNull(edu.get("school")),
                    JsonSupport.textOrNull(edu.get("major")),
                    JsonSupport.textOrNull(edu.get("degree")));
            if (line != null) {
                addFact(facts, "教育背景：" + line);
            }
        }
        for (Map<String, Object> exp : JsonSupport.asListOfMaps(sanitizedResume.get("experiences"))) {
            if (facts.size() >= 4) {
                break;
            }
            String head = joinNonBlank(" ", JsonSupport.textOrNull(exp.get("company")),
                    JsonSupport.textOrNull(exp.get("title")));
            String desc = JsonSupport.textOrNull(exp.get("description"));
            String line = joinNonBlank("：", head, desc);
            if (line != null) {
                addFact(facts, "经历：" + abbreviate(line, 260));
            }
        }
        for (Map<String, Object> proj : JsonSupport.asListOfMaps(sanitizedResume.get("projects"))) {
            if (facts.size() >= 5) {
                break;
            }
            String head = joinNonBlank(" ", JsonSupport.textOrNull(proj.get("name")),
                    JsonSupport.textOrNull(proj.get("role")));
            String desc = JsonSupport.textOrNull(proj.get("description"));
            String line = joinNonBlank("：", head, desc);
            if (line != null) {
                addFact(facts, "项目：" + abbreviate(line, 260));
            }
        }
        List<String> skills = JsonSupport.toStringList(sanitizedResume.get("skills"));
        if (!skills.isEmpty() && facts.size() < 5) {
            addFact(facts, "专业技能：" + String.join("、", skills.subList(0, Math.min(skills.size(), 8))));
        }
        return facts;
    }

    /** 规范化并校验 publicFacts，factKey 缺省补 PUB_n。 */
    public List<Map<String, Object>> normalizePublicFacts(Object rawFacts, Map<String, Object> sanitizedResume) {
        List<Map<String, Object>> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (rawFacts instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> m = JsonSupport.asMap(item);
                String text = JsonSupport.textOrNull(m.get("text"));
                if (text == null || text.isBlank()) {
                    throw new BizException(CommonErrorCode.PARAM_INVALID, "publicFacts 每项 text 不能为空");
                }
                String key = JsonSupport.textOrDefault(m.get("factKey"), "PUB_" + (result.size() + 1));
                if (!seen.add(key)) {
                    throw new BizException(CommonErrorCode.PARAM_INVALID, "factKey 不能重复: " + key);
                }
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("factKey", key);
                f.put("text", cleanText(text, null, null, 1500));
                result.add(f);
            }
        } else {
            result = buildPublicFactsFromResume(sanitizedResume);
            for (Map<String, Object> f : result) {
                seen.add(String.valueOf(f.get("factKey")));
            }
        }
        return result;
    }

    /** 校验 hiddenLayers：每层 factKey 非空且不重复、triggerTags 非空合法、layerText 非空；允许整体为空数组（自定义补充）。 */
    public List<Map<String, Object>> validateHiddenLayers(Object rawLayers, Set<String> existingFactKeys) {
        List<Map<String, Object>> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>(existingFactKeys == null ? Set.of() : existingFactKeys);
        if (rawLayers == null) {
            return result;
        }
        if (!(rawLayers instanceof List<?> list)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "hiddenLayers 必须为数组");
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?>)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "hiddenLayers 每项必须为对象");
            }
            Map<String, Object> m = JsonSupport.asMap(item);
            String factKey = JsonSupport.textOrNull(m.get("factKey"));
            if (factKey == null || factKey.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "hiddenLayers.factKey 不能为空");
            }
            factKey = factKey.trim();
            if (!factKey.matches("[A-Za-z0-9_-]{2,64}")) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "factKey 格式须为 2–64 位字母数字下划线: " + factKey);
            }
            if (!seen.add(factKey)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "factKey 不能重复: " + factKey);
            }
            List<String> tags = JsonSupport.toStringList(m.get("triggerTags"));
            if (tags.isEmpty()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "hiddenLayers.triggerTags 不能为空: " + factKey);
            }
            List<String> cleanTags = new ArrayList<>();
            for (String tag : tags) {
                String upper = tag.toUpperCase();
                if (!CoachConstants.VALID_LAYER_TRIGGER_TAGS.contains(upper)) {
                    throw new BizException(CommonErrorCode.PARAM_INVALID,
                            "不支持的触发标签 " + tag + "，允许 S_BACKGROUND/T_GOAL/A_PERSONAL_ACTION/R_QUANTIFIED_RESULT/TRADEOFF");
                }
                if (!cleanTags.contains(upper)) {
                    cleanTags.add(upper);
                }
            }
            String layerText = JsonSupport.textOrNull(m.get("layerText"));
            if (layerText == null || layerText.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "hiddenLayers.layerText 不能为空: " + factKey);
            }
            if (layerText.length() > 2000) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "hiddenLayers.layerText 不能超过 2000 字: " + factKey);
            }
            Map<String, Object> layer = new LinkedHashMap<>();
            layer.put("factKey", factKey);
            layer.put("triggerTags", cleanTags);
            layer.put("layerText", cleanText(layerText, null, null, 2000));
            result.add(layer);
        }
        return result;
    }

    /** 规范化吸引顾虑脚本。 */
    public List<Map<String, Object>> normalizeConcerns(Object rawConcerns) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (rawConcerns instanceof List<?> list) {
            int idx = 1;
            for (Object item : list) {
                Map<String, Object> m = JsonSupport.asMap(item);
                String hint = firstNonBlank(text(m.get("questionHint")), text(m.get("question")), text(m.get("text")));
                if (hint == null || hint.isBlank()) {
                    continue;
                }
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("concernCode", JsonSupport.textOrDefault(m.get("concernCode"), "C" + idx));
                c.put("questionHint", cleanText(hint, null, null, 300));
                out.add(c);
                idx++;
            }
        }
        return out;
    }

    public String cleanText(Object value, String realName, String replacementLabel, int maxLen) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value);
        if (realName != null && realName.length() >= 2 && replacementLabel != null) {
            s = s.replace(realName, replacementLabel);
        }
        s = PHONE_PATTERN.matcher(s).replaceAll("[已隐去号码]");
        s = LONG_DIGITS_PATTERN.matcher(s).replaceAll("[已隐去号码]");
        s = ID_CARD_PATTERN.matcher(s).replaceAll("[已隐去证件号]");
        s = EMAIL_PATTERN.matcher(s).replaceAll("[已隐去邮箱]");
        s = s.trim();
        return abbreviate(s, maxLen);
    }

    private List<Map<String, Object>> whitelistItems(Object rawList, String[] keys, String realName, String label) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> item : JsonSupport.asListOfMaps(rawList)) {
            Map<String, Object> clean = new LinkedHashMap<>();
            for (String k : keys) {
                int max = k.endsWith("description") ? 1500 : 120;
                clean.put(k, cleanText(item.get(k), realName, label, max));
            }
            if (hasAnyNonBlank(clean)) {
                out.add(clean);
            }
        }
        return out;
    }

    private static boolean hasAnyNonBlank(Map<String, Object> map) {
        for (Object v : map.values()) {
            if (v != null && !String.valueOf(v).isBlank()) {
                return true;
            }
        }
        return false;
    }

    private static void addFact(List<Map<String, Object>> facts, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("factKey", "PUB_" + (facts.size() + 1));
        f.put("text", abbreviate(text, 300));
        facts.add(f);
    }

    private static String abbreviate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static String joinNonBlank(String sep, String... parts) {
        List<String> nonBlank = new ArrayList<>();
        for (String p : parts) {
            if (p != null && !p.isBlank()) {
                nonBlank.add(p.trim());
            }
        }
        return nonBlank.isEmpty() ? null : String.join(sep, nonBlank);
    }

    private static String text(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }
}
