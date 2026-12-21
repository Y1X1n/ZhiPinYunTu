package com.zhipinyuntu.resume.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.client.JobClient;
import com.zhipinyuntu.resume.client.JobSnapshot;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Project;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.domain.ResumeVisibility;
import com.zhipinyuntu.resume.dto.TalentRecommendResponse;
import com.zhipinyuntu.resume.dto.TalentSummary;
import com.zhipinyuntu.resume.error.ResumeErrorCode;
import com.zhipinyuntu.resume.repository.ResumeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 推荐候选人（M5_CONTRACTS §2，HR-CAND-07 规则版 / PRD D19；M8 契约 §6 向量补充召回）。
 *
 * <ul>
 *   <li>仅 HR 可调用（其他角色一律 20003）；{@code jobId} 缺失 / 非数字 → 10002；</li>
 *   <li>调 job-service 内部接口取职位快照（{@link JobClient}，X-Internal-Token，超时 5s）：
 *       不存在 / 调用失败 → 40010，{@code status != PUBLISHED} → 40002；</li>
 *   <li>关键词提取见 {@link JobKeywordExtractor}（profile.skills + title + category）；</li>
 *   <li>仅遍历 {@code visibility=OPEN_TO_RECOMMEND} 的简历（复用 M4 查询逻辑），在其 skills /
 *       selfEvaluation / 经历 description / 项目 description 中忽略大小写包含匹配关键词；</li>
 *   <li>{@code matchCount} 为命中的关键词个数（去重）；仅 {@code matchCount > 0} 入选；
 *       按 {@code matchCount DESC, updatedAt DESC}（并列时 resumeId 升序）取 {@code limit} 条
 *       （默认 10，钳制到 [1, 30]）；</li>
 *   <li>规则结果之后追加向量召回（best-effort）：调 {@link AiClient#recommendResumes}
 *       （queryId=jobId、queryText=title + 关键词、topK=min(limit*2, 30)），对返回的简历 id 取 Mongo 文档
 *       （visibility 必须 {@code OPEN_TO_RECOMMEND}），未在结果中的用同一 {@code score} 计算
 *       matchCount/matchedSkills（可能 0）并生成同样脱敏 {@code Item} 追加到末尾（去重）直到 limit；
 *       向量失败 / 无命中时行为与仅规则版一致；</li>
 *   <li>响应仅脱敏摘要（姓名同人才搜索脱敏），不返回手机 / 邮箱 / 自我评价 / 完整经历描述。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class TalentRecommendService {

    private static final Logger log = LoggerFactory.getLogger(TalentRecommendService.class);

    /** 默认返回条数。 */
    public static final int DEFAULT_LIMIT = 10;
    /** 最大返回条数（越界钳制到该值）。 */
    public static final int MAX_LIMIT = 30;
    /** matchedSkills 上限。 */
    static final int MAX_MATCHED_SKILLS = 10;

    private static final String JOB_STATUS_PUBLISHED = "PUBLISHED";

    /**
     * 推荐排序：{@code matchCount} 降序，其次 {@code updatedAt} 降序（按真实时间比较，缺失视为最旧），
     * resumeId 升序保证稳定。
     */
    private static final Comparator<Scored> RECOMMEND_ORDER = (a, b) -> {
        int cmp = Integer.compare(b.matchCount(), a.matchCount());
        if (cmp != 0) {
            return cmp;
        }
        cmp = ResumeService.compareUpdatedAt(
                b.document().getUpdatedAt(), a.document().getUpdatedAt());
        if (cmp != 0) {
            return cmp;
        }
        String idA = a.document().getId() == null ? "" : a.document().getId();
        String idB = b.document().getId() == null ? "" : b.document().getId();
        return idA.compareTo(idB);
    };

    private final ResumeRepository resumeRepository;
    private final JobClient jobClient;
    private final AiClient aiClient;

    public TalentRecommendService(ResumeRepository resumeRepository, JobClient jobClient, AiClient aiClient) {
        this.resumeRepository = resumeRepository;
        this.jobClient = jobClient;
        this.aiClient = aiClient;
    }

    /**
     * 推荐候选人（规则版为主序 + 向量补充召回）。
     *
     * @param role       当前登录角色（仅 HR 可用，否则 20003）
     * @param jobIdParam 职位 id 原始入参（缺失 / 非数字 → 10002）
     * @param limitParam 返回条数（越界钳制到 [1, 30]）
     * @return 推荐响应（jobId / jobTitle / keywords / items）
     */
    public TalentRecommendResponse recommend(String role, String jobIdParam, int limitParam) {
        if (!ResumeService.ROLE_HR.equals(role)) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        long requestedJobId = parseJobId(jobIdParam);
        int limit = clampLimit(limitParam);

        JobSnapshot job = jobClient.getJob(requestedJobId);
        if (job == null) {
            throw new BizException(ResumeErrorCode.JOB_NOT_FOUND);
        }
        if (!JOB_STATUS_PUBLISHED.equals(job.status())) {
            throw new BizException(ResumeErrorCode.JOB_OFFLINE);
        }

        List<String> keywords = JobKeywordExtractor.extract(job.profile(), job.title(), job.category());

        List<Scored> scored = new ArrayList<>();
        List<ResumeDocument> docs = resumeRepository.findOpenToRecommend();
        if (docs != null) {
            for (ResumeDocument doc : docs) {
                if (doc == null || !ResumeVisibility.OPEN_TO_RECOMMEND.name().equals(doc.getVisibility())) {
                    continue;
                }
                Scored candidate = score(doc, keywords);
                if (candidate.matchCount() > 0) {
                    scored.add(candidate);
                }
            }
        }
        scored.sort(RECOMMEND_ORDER);

        long jobId = job.id() != null ? job.id() : requestedJobId;
        List<TalentRecommendResponse.Item> items = new ArrayList<>();
        Set<String> includedIds = new HashSet<>();
        for (Scored candidate : scored) {
            if (items.size() >= limit) {
                break;
            }
            items.add(toItem(candidate));
            if (candidate.document().getId() != null) {
                includedIds.add(candidate.document().getId());
            }
        }

        // M8 契约 §6：规则结果未满 limit 时追加向量召回（best-effort，去重，仅 OPEN_TO_RECOMMEND）
        if (items.size() < limit) {
            appendVectorHits(items, includedIds, jobId, job.title(), keywords, limit);
        }
        return new TalentRecommendResponse(jobId, job.title(), keywords, List.copyOf(items));
    }

    /**
     * 向量补充召回：调 AI recommendResumes 取简历 id 序列 → 一次批量取 Mongo 文档（{@link ResumeRepository#findByIds}，
     * 仅 OPEN_TO_RECOMMEND）→ 按 AI 返回顺序重排，未在既有结果中则用同一打分逻辑生成脱敏 Item 追加末尾，直到 limit。
     * 任何失败静默忽略（保持现状）。
     */
    private void appendVectorHits(List<TalentRecommendResponse.Item> items, Set<String> includedIds,
                                  long jobId, String title, List<String> keywords, int limit) {
        String queryText = ((title == null ? "" : title) + " " + String.join(" ", keywords)).trim();
        int topK = Math.min(limit * 2, MAX_LIMIT);
        List<String> vectorIds;
        try {
            vectorIds = aiClient.recommendResumes(String.valueOf(jobId), queryText, topK);
        } catch (RuntimeException ex) {
            log.warn("简历向量推荐失败（忽略，仅返回规则结果）jobId={}: {}", jobId, ex.toString());
            return;
        }
        if (vectorIds == null || vectorIds.isEmpty()) {
            return;
        }
        // 候选 id：去空、去重、跳过已在规则结果中的 id（保持 AI 返回顺序）
        Set<String> candidates = new LinkedHashSet<>();
        for (String resumeId : vectorIds) {
            if (resumeId != null && !resumeId.isBlank() && !includedIds.contains(resumeId)) {
                candidates.add(resumeId);
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        List<ResumeDocument> documents;
        try {
            documents = resumeRepository.findByIds(List.copyOf(candidates));
        } catch (RuntimeException ex) {
            log.warn("批量读取向量召回简历失败（忽略）jobId={}: {}", jobId, ex.toString());
            return;
        }
        Map<String, ResumeDocument> byId = new HashMap<>();
        if (documents != null) {
            for (ResumeDocument document : documents) {
                if (document != null && document.getId() != null) {
                    byId.put(document.getId(), document);
                }
            }
        }
        for (String resumeId : vectorIds) {
            if (items.size() >= limit) {
                break;
            }
            if (resumeId == null || resumeId.isBlank() || includedIds.contains(resumeId)) {
                continue;
            }
            ResumeDocument doc = byId.get(resumeId);
            if (doc == null || !ResumeVisibility.OPEN_TO_RECOMMEND.name().equals(doc.getVisibility())) {
                continue;
            }
            items.add(toItem(score(doc, keywords)));
            includedIds.add(resumeId);
        }
    }

    /**
     * {@code jobId} 解析：缺失 / 空白 / 非整数 → 10002。
     */
    private static long parseJobId(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "jobId 不能为空");
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "jobId 必须为数字");
        }
    }

    /**
     * limit 钳制：小于 1 视为 1，大于 30 截为 30。
     */
    static int clampLimit(int limit) {
        if (limit < 1) {
            return 1;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    // ---- 打分 ----

    /**
     * 对单份简历打分：命中关键词数（去重）与命中技能 / 关键词列表。
     */
    private static Scored score(ResumeDocument doc, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return new Scored(doc, 0, List.of());
        }
        List<String> skills = nonBlankSkills(doc.getSkills());
        List<String> lowerSkills = new ArrayList<>(skills.size());
        for (String skill : skills) {
            lowerSkills.add(skill.toLowerCase(Locale.ROOT));
        }
        List<String> matchedKeywords = new ArrayList<>();
        for (String keyword : keywords) {
            String lowerKeyword = keyword.toLowerCase(Locale.ROOT);
            if (matchesResume(doc, lowerSkills, lowerKeyword)) {
                matchedKeywords.add(keyword);
            }
        }
        int matchCount = matchedKeywords.size();
        if (matchCount == 0) {
            return new Scored(doc, 0, List.of());
        }
        return new Scored(doc, matchCount, buildMatchedSkills(skills, matchedKeywords));
    }

    /**
     * 关键词是否在简历中命中：skills（忽略大小写包含）、selfEvaluation、各经历 description、
     * 各项目 description（均忽略大小写包含）。
     */
    private static boolean matchesResume(ResumeDocument doc, List<String> lowerSkills, String lowerKeyword) {
        for (String lowerSkill : lowerSkills) {
            if (lowerSkill.contains(lowerKeyword)) {
                return true;
            }
        }
        if (containsIgnoreCase(doc.getSelfEvaluation(), lowerKeyword)) {
            return true;
        }
        if (doc.getExperiences() != null) {
            for (Experience experience : doc.getExperiences()) {
                if (experience != null && containsIgnoreCase(experience.getDescription(), lowerKeyword)) {
                    return true;
                }
            }
        }
        if (doc.getProjects() != null) {
            for (Project project : doc.getProjects()) {
                if (project != null && containsIgnoreCase(project.getDescription(), lowerKeyword)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 命中技能 / 关键词：优先取简历 skills 原文中命中的技能（保序、忽略大小写去重），
     * 不足 {@value #MAX_MATCHED_SKILLS} 时用未被技能覆盖的命中关键词补齐；最多 10 个。
     */
    private static List<String> buildMatchedSkills(List<String> skills, List<String> matchedKeywords) {
        Map<String, String> collected = new LinkedHashMap<>();
        for (String skill : skills) {
            if (collected.size() >= MAX_MATCHED_SKILLS) {
                break;
            }
            String lowerSkill = skill.toLowerCase(Locale.ROOT);
            if (containsAnyKeyword(lowerSkill, matchedKeywords)) {
                collected.putIfAbsent(lowerSkill, skill);
            }
        }
        for (String keyword : matchedKeywords) {
            if (collected.size() >= MAX_MATCHED_SKILLS) {
                break;
            }
            String key = keyword.toLowerCase(Locale.ROOT);
            if (!coveredByCollected(key, collected)) {
                collected.putIfAbsent(key, keyword);
            }
        }
        return List.copyOf(collected.values());
    }

    private static boolean containsAnyKeyword(String lowerSkill, List<String> matchedKeywords) {
        for (String keyword : matchedKeywords) {
            if (lowerSkill.contains(keyword.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 关键词是否已被已收集的技能 / 关键词覆盖（双向包含，避免 "Spring" 与 "Spring Boot" 重复）。
     */
    private static boolean coveredByCollected(String lowerKeyword, Map<String, String> collected) {
        for (String chosen : collected.keySet()) {
            if (chosen.contains(lowerKeyword) || lowerKeyword.contains(chosen)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsIgnoreCase(String text, String lowerKeyword) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    private static List<String> nonBlankSkills(List<String> rawSkills) {
        if (rawSkills == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String skill : rawSkills) {
            if (skill != null && !skill.isBlank()) {
                result.add(skill.trim());
            }
        }
        return result;
    }

    private static TalentRecommendResponse.Item toItem(Scored scored) {
        TalentSummary summary = ResumeService.toTalentSummary(scored.document());
        return new TalentRecommendResponse.Item(
                summary.resumeId(),
                summary.name(),
                summary.expectedCity(),
                summary.expectedCategory(),
                summary.expectedSalaryMin(),
                summary.expectedSalaryMax(),
                summary.workType(),
                summary.skills(),
                summary.latestExperience(),
                summary.updatedAt(),
                scored.matchedSkills(),
                scored.matchCount());
    }

    /**
     * 打分中间结果。
     */
    private record Scored(ResumeDocument document, int matchCount, List<String> matchedSkills) {
    }
}
