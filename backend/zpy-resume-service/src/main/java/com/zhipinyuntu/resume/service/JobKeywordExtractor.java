package com.zhipinyuntu.resume.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 岗位关键词提取（M5_CONTRACTS §2 推荐候选人规则版）。
 *
 * <p>来源：{@code profile.skills}（安全解析，profile 可为 JsonNode / Map / JSON 字符串）+ {@code title}
 * + {@code category}。规则：</p>
 * <ul>
 *   <li>英文 / 数字：按非字母数字字符切分为 token，丢弃长度 &lt; 2、纯数字与常见停用词
 *       （the / and / for / with / to / of / in 等）；</li>
 *   <li>中文：先剥离常见岗位停用短语（工程师 / 开发 / 资深 / 高级 等），剩余片段长度 ≤ 4 时保留整段
 *       （如「Java后端开发工程师」→「后端」、「前端开发工程师」→「前端」），更长片段按 2-gram 切分；</li>
 *   <li>技能原文（如 {@code "Spring Boot"}、{@code "Node.js"}、{@code "C++"}）先整体保留，再按上述规则切分；
 *       技能中的中文整词（长度 ≤ {@value #SKILL_CJK_WHOLE_MAX}）保留整段而不拆 2-gram，
 *       避免「分布式系统」拆出「式系」等噪声；</li>
 *   <li>按小写去重、保留首次出现的原大小写，最多输出 {@value #MAX_KEYWORDS} 个。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
final class JobKeywordExtractor {

    /** 关键词上限。 */
    static final int MAX_KEYWORDS = 30;

    /** 标题 / 类别中文片段保留整段的最大长度（超过则按 2-gram 切分）。 */
    private static final int TEXT_CJK_WHOLE_MAX = 4;
    /** 技能中文整词保留的最大长度（技能为原子词，避免拆出跨词噪声）。 */
    private static final int SKILL_CJK_WHOLE_MAX = 6;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 英文停用词（长度 &lt; 2 的 token 另行丢弃）。 */
    private static final Set<String> EN_STOP_WORDS = Set.of(
            "a", "an", "the", "and", "or", "for", "with", "to", "of", "in", "on", "at", "by",
            "is", "are", "was", "were", "be", "as", "it", "this", "that", "we", "you", "they",
            "our", "your", "from", "will", "can", "etc", "job");

    /** 中文停用短语（按长度降序剥离）。 */
    private static final List<String> ZH_STOP_PHRASES = List.of(
            "工程师", "资深", "高级", "中级", "初级", "开发", "研发", "负责", "相关", "经验",
            "优先", "熟悉", "掌握", "精通", "具备", "岗位", "职位", "以及", "或者", "我们",
            "的", "和", "与", "或", "等").stream()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .toList();

    private JobKeywordExtractor() {
    }

    /**
     * 提取岗位关键词。
     *
     * @param profile  岗位画像（JsonNode / Map / JSON 字符串 / null，均安全处理）
     * @param title    职位名称
     * @param category 职位类别
     * @return 去重后的关键词（保序，最多 {@value #MAX_KEYWORDS} 个）
     */
    static List<String> extract(Object profile, String title, String category) {
        Map<String, String> keywords = new LinkedHashMap<>();
        for (String skill : extractProfileSkills(profile)) {
            addSkill(keywords, skill);
        }
        addText(keywords, title, TEXT_CJK_WHOLE_MAX);
        addText(keywords, category, TEXT_CJK_WHOLE_MAX);
        return List.copyOf(keywords.values());
    }

    // ---- profile.skills 安全解析 ----

    private static List<String> extractProfileSkills(Object profile) {
        List<String> skills = new ArrayList<>();
        JsonNode node = toJsonNode(profile);
        if (node == null || node.isNull() || node.isMissingNode()) {
            return skills;
        }
        JsonNode skillsNode;
        if (node.isObject()) {
            skillsNode = node.get("skills");
        } else if (node.isArray() || node.isTextual()) {
            skillsNode = node;
        } else {
            return skills;
        }
        if (skillsNode == null || skillsNode.isNull()) {
            return skills;
        }
        if (skillsNode.isTextual()) {
            for (String part : skillsNode.asText().split("[,，、;；]+")) {
                skills.add(part);
            }
        } else if (skillsNode.isArray()) {
            for (JsonNode element : skillsNode) {
                if (element == null || element.isNull()) {
                    continue;
                }
                if (element.isTextual()) {
                    skills.add(element.asText());
                } else if (element.isObject()) {
                    for (String key : new String[]{"name", "skill", "title"}) {
                        JsonNode value = element.get(key);
                        if (value != null && value.isTextual()) {
                            skills.add(value.asText());
                            break;
                        }
                    }
                }
            }
        }
        return skills;
    }

    private static JsonNode toJsonNode(Object profile) {
        if (profile == null) {
            return null;
        }
        if (profile instanceof JsonNode node) {
            return node;
        }
        if (profile instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                return MAPPER.readTree(trimmed);
            } catch (Exception ex) {
                return null;
            }
        }
        try {
            return MAPPER.valueToTree(profile);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // ---- 分词 ----

    private static void addSkill(Map<String, String> keywords, String skill) {
        if (skill == null) {
            return;
        }
        String normalized = skill.trim().replaceAll("\\s+", " ");
        if (normalized.isEmpty()) {
            return;
        }
        addKeyword(keywords, normalized);
        addText(keywords, normalized, SKILL_CJK_WHOLE_MAX);
    }

    /**
     * 按英文字母数字 / 中文 / 分隔符切分文本并加入关键词。
     *
     * @param cjkWholeMax 中文片段保留整段的最大长度（超过则按 2-gram 切分）
     */
    private static void addText(Map<String, String> keywords, String text, int cjkWholeMax) {
        if (text == null || text.isEmpty()) {
            return;
        }
        StringBuilder ascii = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isAsciiAlnum(cp)) {
                flushCjk(keywords, cjk, cjkWholeMax);
                ascii.appendCodePoint(cp);
            } else if (isCjk(cp)) {
                flushAscii(keywords, ascii);
                cjk.appendCodePoint(cp);
            } else {
                flushAscii(keywords, ascii);
                flushCjk(keywords, cjk, cjkWholeMax);
            }
        }
        flushAscii(keywords, ascii);
        flushCjk(keywords, cjk, cjkWholeMax);
    }

    private static boolean isAsciiAlnum(int cp) {
        return (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') || (cp >= '0' && cp <= '9');
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF);
    }

    private static void flushAscii(Map<String, String> keywords, StringBuilder buf) {
        if (buf.length() == 0) {
            return;
        }
        String token = buf.toString();
        buf.setLength(0);
        if (token.length() < 2) {
            return;
        }
        boolean hasLetter = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                hasLetter = true;
                break;
            }
        }
        if (!hasLetter) {
            return;
        }
        if (EN_STOP_WORDS.contains(token.toLowerCase(Locale.ROOT))) {
            return;
        }
        addKeyword(keywords, token);
    }

    private static void flushCjk(Map<String, String> keywords, StringBuilder buf, int cjkWholeMax) {
        if (buf.length() == 0) {
            return;
        }
        String run = buf.toString();
        buf.setLength(0);
        for (String segment : stripZhStopPhrases(run).split("\\s+")) {
            if (segment.isEmpty()) {
                continue;
            }
            int[] cps = segment.codePoints().toArray();
            if (cps.length < 2) {
                continue;
            }
            if (cps.length <= cjkWholeMax) {
                addKeyword(keywords, segment);
            } else {
                for (int i = 0; i + 1 < cps.length; i++) {
                    addKeyword(keywords, new String(cps, i, 2));
                }
            }
        }
    }

    private static String stripZhStopPhrases(String run) {
        String current = run;
        for (String stop : ZH_STOP_PHRASES) {
            if (current.isEmpty()) {
                break;
            }
            current = current.replace(stop, " ");
        }
        return current.trim();
    }

    private static void addKeyword(Map<String, String> keywords, String raw) {
        if (raw == null) {
            return;
        }
        String token = raw.trim();
        if (token.length() < 2) {
            return;
        }
        if (keywords.size() >= MAX_KEYWORDS) {
            return;
        }
        String key = token.toLowerCase(Locale.ROOT);
        keywords.putIfAbsent(key, token);
    }
}
