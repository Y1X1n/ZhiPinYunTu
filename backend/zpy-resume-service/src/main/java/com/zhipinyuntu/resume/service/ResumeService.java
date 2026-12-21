package com.zhipinyuntu.resume.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.resume.client.AiClient;
import com.zhipinyuntu.resume.domain.BasicInfo;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.domain.ResumeVisibility;
import com.zhipinyuntu.resume.dto.ResumeRequest;
import com.zhipinyuntu.resume.dto.ResumeResponse;
import com.zhipinyuntu.resume.dto.TalentSummary;
import com.zhipinyuntu.resume.dto.VisibilityResponse;
import com.zhipinyuntu.resume.error.ResumeErrorCode;
import com.zhipinyuntu.resume.repository.ResumeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 简历管理业务（M1_CONTRACTS §5，MongoDB 集合 resumes；M4_CONTRACTS §2 增量）。
 *
 * <ul>
 *   <li>本人简历列表（默认简历排前）、创建（首份自动默认，可见性恒为 {@code APPLICATIONS_ONLY}）、
 *       更新（本人；保留服务器 {@code isDefault/visibility/lastDiagnosis/diagnosedAt/createdAt}）、
 *       查看（本人或 ADMIN）、删除（本人；删除默认简历时把最早一份设为默认）；</li>
 *   <li>设为默认（本人；先清空同用户其余默认标记再置 true）；设置可见性（本人；仅两个枚举，非法 10002）；</li>
 *   <li>人才搜索（仅 HR，否则 20003）：仅检索 {@code visibility=OPEN_TO_RECOMMEND} 的简历，
 *       支持 keyword / city / category 过滤，按 updatedAt DESC 分页，仅返回脱敏摘要 {@link TalentSummary}；</li>
 *   <li>AI 诊断：调用 AI-PRS-02，失败 41003；成功保存 {@code lastDiagnosis + diagnosedAt}。</li>
 *   <li>简历向量（M8 契约 §6）：create / update / setDefault / setVisibility 成功后 best-effort 调
 *       {@link AiClient#embedResume}（传保存后的最新文档，含 visibility）；delete 成功后 best-effort
 *       {@link AiClient#removeResume}；同步调用内部 catch，失败不影响主流程与返回。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class ResumeService {

    private static final Logger log = LoggerFactory.getLogger(ResumeService.class);

    /** 管理端角色：可查看任意简历。 */
    public static final String ROLE_ADMIN = "ADMIN";
    /** HR 角色：可调用人才搜索。 */
    public static final String ROLE_HR = "HR";

    /** 人才搜索默认每页条数。 */
    private static final int TALENT_DEFAULT_PAGE_SIZE = 10;
    /** 原名为空时的脱敏姓名占位。 */
    private static final String MASKED_EMPTY_NAME = "求*";

    /**
     * 人才搜索排序：{@code updatedAt} 降序（按真实时间比较，缺失 / 非法视为最旧），id 升序保证分页稳定。
     */
    private static final Comparator<ResumeDocument> TALENT_ORDER = (a, b) -> {
        int cmp = compareUpdatedAt(b.getUpdatedAt(), a.getUpdatedAt());
        if (cmp != 0) {
            return cmp;
        }
        String idA = a.getId() == null ? "" : a.getId();
        String idB = b.getId() == null ? "" : b.getId();
        return idA.compareTo(idB);
    };

    private final ResumeRepository resumeRepository;
    private final AiClient aiClient;
    private final ObjectMapper objectMapper;

    public ResumeService(ResumeRepository resumeRepository, AiClient aiClient, ObjectMapper objectMapper) {
        this.resumeRepository = resumeRepository;
        this.aiClient = aiClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 本人简历列表（默认简历排前）。
     */
    public List<ResumeResponse> listMine(long uid) {
        return resumeRepository.findByUserId(uid).stream()
                .map(ResumeResponse::from)
                .toList();
    }

    /**
     * 创建简历：首份自动 {@code isDefault=true}；可见性恒为 {@code APPLICATIONS_ONLY}
     * （请求体中的 visibility 一律忽略）；返回完整简历（{@code id} 为 UUID）。
     */
    public ResumeResponse create(long uid, ResumeRequest request) {
        boolean first = resumeRepository.countByUserId(uid) == 0;
        String now = OffsetDateTime.now().toString();
        ResumeDocument doc = new ResumeDocument();
        doc.setId(UUID.randomUUID().toString());
        doc.setUserId(uid);
        doc.setIsDefault(first);
        doc.setVisibility(ResumeVisibility.APPLICATIONS_ONLY.name());
        applyRequest(doc, request);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        ResumeDocument saved = resumeRepository.save(doc);
        embedQuietly(saved);
        return ResumeResponse.from(saved);
    }

    /**
     * 更新简历（仅本人；非本人 20003，不存在 41001）；保留 {@code isDefault/visibility/lastDiagnosis/diagnosedAt/createdAt}
     * ——请求体中的 visibility 一律忽略（改可见性走 {@link #setVisibility}）。
     */
    public ResumeResponse update(long uid, String id, ResumeRequest request) {
        ResumeDocument doc = requireOwned(uid, id);
        applyRequest(doc, request);
        doc.setUpdatedAt(OffsetDateTime.now().toString());
        ResumeDocument saved = resumeRepository.save(doc);
        embedQuietly(saved);
        return ResumeResponse.from(saved);
    }

    /**
     * 设为默认简历（仅本人；不存在 41001，非本人 20003）：先把同用户全部简历 {@code isDefault=false}，
     * 再把目标简历置为 {@code true}（顺序执行以尽量保证任一时刻最多一份默认）；返回更新后的简历对象。
     */
    public ResumeResponse setDefault(long uid, String id) {
        ResumeDocument doc = requireOwned(uid, id);
        resumeRepository.clearDefaultFlag(uid);
        doc.setIsDefault(true);
        doc.setUpdatedAt(OffsetDateTime.now().toString());
        ResumeDocument saved = resumeRepository.save(doc);
        embedQuietly(saved);
        return ResumeResponse.from(saved);
    }

    /**
     * 设置简历可见性（仅本人；不存在 41001，非本人 20003）：仅接受
     * {@code APPLICATIONS_ONLY} / {@code OPEN_TO_RECOMMEND}（其余含 null / 空串 / 大小写不符 10002）；
     * 更新并返回 {@code {id, visibility}}。
     */
    public VisibilityResponse setVisibility(long uid, String id, String visibility) {
        if (!ResumeVisibility.isValid(visibility)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "visibility 仅支持 APPLICATIONS_ONLY 或 OPEN_TO_RECOMMEND");
        }
        ResumeDocument doc = requireOwned(uid, id);
        doc.setVisibility(visibility);
        doc.setUpdatedAt(OffsetDateTime.now().toString());
        ResumeDocument saved = resumeRepository.save(doc);
        embedQuietly(saved);
        return new VisibilityResponse(saved.getId(), ResumeVisibility.normalize(saved.getVisibility()));
    }

    /**
     * HR 人才搜索（M4_CONTRACTS §2）：仅 HR 可调用（其他角色含 ADMIN / SEEKER 一律 20003）；
     * 仅检索 {@code visibility=OPEN_TO_RECOMMEND} 的简历（历史文档缺省字段不算）；
     *
     * <ul>
     *   <li>{@code keyword}：对 skills / experiences[].description / selfEvaluation / basic.name 忽略大小写包含匹配；</li>
     *   <li>{@code city}：精确匹配 {@code intent.expectedCity}（首尾空白忽略）；</li>
     *   <li>{@code category}：对 {@code intent.expectedCategory} 忽略大小写包含匹配；</li>
     *   <li>按 updatedAt DESC 排序后内存分页；每条仅返回脱敏摘要 {@link TalentSummary}。</li>
     * </ul>
     */
    public PageResult<TalentSummary> talentSearch(String role, String keyword, String city, String category,
                                                  int pageParam, int pageSizeParam) {
        if (!ROLE_HR.equals(role)) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, TALENT_DEFAULT_PAGE_SIZE);

        String keywordFilter = trimToNull(keyword);
        String cityFilter = trimToNull(city);
        String categoryFilter = trimToNull(category);
        String keywordLower = keywordFilter == null ? null : keywordFilter.toLowerCase(Locale.ROOT);
        String categoryLower = categoryFilter == null ? null : categoryFilter.toLowerCase(Locale.ROOT);

        List<TalentSummary> matched = new ArrayList<>();
        List<ResumeDocument> docs = resumeRepository.findOpenToRecommend();
        if (docs != null) {
            docs.stream()
                    .filter(doc -> doc != null
                            && ResumeVisibility.OPEN_TO_RECOMMEND.name().equals(doc.getVisibility()))
                    .filter(doc -> keywordLower == null || matchesKeyword(doc, keywordLower))
                    .filter(doc -> cityFilter == null || matchesCity(doc, cityFilter))
                    .filter(doc -> categoryLower == null || matchesCategory(doc, categoryLower))
                    .sorted(TALENT_ORDER)
                    .map(ResumeService::toTalentSummary)
                    .forEach(matched::add);
        }
        long total = matched.size();
        long from = (long) (page - 1) * pageSize;
        if (from >= total) {
            return PageResult.of(total, page, pageSize, List.of());
        }
        int start = (int) from;
        int end = (int) Math.min(from + pageSize, total);
        return PageResult.of(total, page, pageSize, List.copyOf(matched.subList(start, end)));
    }

    /**
     * 查看单份简历：本人或 ADMIN；其他 20003；不存在 41001。
     */
    public ResumeResponse get(long uid, String role, String id) {
        ResumeDocument doc = resumeRepository.findById(id)
                .orElseThrow(() -> new BizException(ResumeErrorCode.RESUME_NOT_FOUND));
        if (!ROLE_ADMIN.equals(role) && doc.getUserId() != uid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return ResumeResponse.from(doc);
    }

    /**
     * 删除简历（仅本人）；若删除的是默认简历，则把该用户最早创建的一份剩余简历设为默认。
     */
    public void delete(long uid, String id) {
        ResumeDocument doc = requireOwned(uid, id);
        boolean wasDefault = doc.getIsDefault();
        resumeRepository.deleteById(doc.getId());
        removeVectorQuietly(doc.getId());
        if (!wasDefault) {
            return;
        }
        resumeRepository.findEarliestByUserId(uid).ifPresent(next -> {
            next.setIsDefault(true);
            next.setUpdatedAt(OffsetDateTime.now().toString());
            resumeRepository.save(next);
        });
    }

    /**
     * AI 简历诊断（本人）：调 AI-PRS-02；成功保存 {@code lastDiagnosis + diagnosedAt} 并返回诊断结果；
     * AI 失败 → 41003（不修改已有诊断）。
     */
    public Map<String, Object> diagnose(long uid, String id) {
        ResumeDocument doc = requireOwned(uid, id);
        Map<String, Object> resumeJson = objectMapper.convertValue(
                ResumeResponse.from(doc), new TypeReference<Map<String, Object>>() {
                });
        Map<String, Object> diagnosis;
        try {
            diagnosis = aiClient.diagnose(resumeJson);
        } catch (BizException ex) {
            if (ex.getCode() == ResumeErrorCode.AI_DIAGNOSE_FAILED.code()) {
                throw ex;
            }
            throw new BizException(ResumeErrorCode.AI_DIAGNOSE_FAILED);
        } catch (RuntimeException ex) {
            throw new BizException(ResumeErrorCode.AI_DIAGNOSE_FAILED);
        }
        String now = OffsetDateTime.now().toString();
        doc.setLastDiagnosis(new LinkedHashMap<>(diagnosis));
        doc.setDiagnosedAt(now);
        doc.setUpdatedAt(now);
        resumeRepository.save(doc);
        return diagnosis;
    }

    /**
     * 读取简历并校验归属（不存在 41001，非本人 20003）。
     */
    private ResumeDocument requireOwned(long uid, String id) {
        ResumeDocument doc = resumeRepository.findById(id)
                .orElseThrow(() -> new BizException(ResumeErrorCode.RESUME_NOT_FOUND));
        if (doc.getUserId() != uid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return doc;
    }

    /**
     * 简历向量写入（best-effort）：同步调用，内部 catch 所有异常，不影响主流程与返回。
     */
    private void embedQuietly(ResumeDocument doc) {
        if (doc == null || doc.getId() == null) {
            return;
        }
        try {
            aiClient.embedResume(doc);
        } catch (RuntimeException ex) {
            log.warn("简历向量同步失败（忽略）id={}: {}", doc.getId(), ex.toString());
        }
    }

    /**
     * 简历向量删除（best-effort）：同步调用，内部 catch 所有异常，不影响主流程与返回。
     */
    private void removeVectorQuietly(String id) {
        if (id == null) {
            return;
        }
        try {
            aiClient.removeResume(id);
        } catch (RuntimeException ex) {
            log.warn("简历向量删除失败（忽略）id={}: {}", id, ex.toString());
        }
    }

    /**
     * 把请求体可编辑字段写入文档；{@code isDefault/visibility} 等服务器字段不在此处修改。
     */
    private static void applyRequest(ResumeDocument doc, ResumeRequest request) {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        doc.setBasic(request.basic());
        doc.setIntent(request.intent());
        doc.setEducations(request.educations() == null ? List.of() : request.educations());
        doc.setExperiences(request.experiences() == null ? List.of() : request.experiences());
        doc.setProjects(request.projects() == null ? List.of() : request.projects());
        doc.setSkills(request.skills() == null ? List.of() : request.skills());
        doc.setSelfEvaluation(request.selfEvaluation() == null ? "" : request.selfEvaluation());
        doc.setAttachment(request.attachment());
    }

    // ---- 人才搜索：过滤 / 排序 / 脱敏 ----

    private static boolean matchesKeyword(ResumeDocument doc, String keywordLower) {
        if (doc.getSkills() != null) {
            for (String skill : doc.getSkills()) {
                if (containsIgnoreCase(skill, keywordLower)) {
                    return true;
                }
            }
        }
        if (doc.getExperiences() != null) {
            for (Experience experience : doc.getExperiences()) {
                if (experience != null && containsIgnoreCase(experience.getDescription(), keywordLower)) {
                    return true;
                }
            }
        }
        if (containsIgnoreCase(doc.getSelfEvaluation(), keywordLower)) {
            return true;
        }
        BasicInfo basic = doc.getBasic();
        return basic != null && containsIgnoreCase(basic.getName(), keywordLower);
    }

    private static boolean matchesCity(ResumeDocument doc, String cityFilter) {
        Intent intent = doc.getIntent();
        if (intent == null || intent.getExpectedCity() == null) {
            return false;
        }
        return intent.getExpectedCity().trim().equals(cityFilter);
    }

    private static boolean matchesCategory(ResumeDocument doc, String categoryLower) {
        Intent intent = doc.getIntent();
        return intent != null && containsIgnoreCase(intent.getExpectedCategory(), categoryLower);
    }

    private static boolean containsIgnoreCase(String text, String lowerKeyword) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 文档 → 脱敏摘要（仅输出契约允许的字段）；包内同时供推荐候选人复用。
     */
    static TalentSummary toTalentSummary(ResumeDocument doc) {
        Intent intent = doc.getIntent();
        BasicInfo basic = doc.getBasic();
        Experience latest = pickLatestExperience(doc.getExperiences());
        TalentSummary.LatestExperience latestExperience = latest == null
                ? null
                : new TalentSummary.LatestExperience(
                        latest.getCompany(), latest.getTitle(), latest.getStartDate(), latest.getEndDate());
        return new TalentSummary(
                doc.getId(),
                maskName(basic == null ? null : basic.getName()),
                intent == null ? null : intent.getExpectedCity(),
                intent == null ? null : intent.getExpectedCategory(),
                intent == null ? null : intent.getExpectedSalaryMin(),
                intent == null ? null : intent.getExpectedSalaryMax(),
                intent == null ? null : intent.getWorkType(),
                doc.getSkills() == null ? List.of() : List.copyOf(doc.getSkills()),
                latestExperience,
                doc.getUpdatedAt());
    }

    /**
     * 姓名脱敏：保留首字 + {@code *}（如 {@code "张三" -> "张*"}）；原名为空（null / 空白）时为 {@code "求*"}。
     */
    static String maskName(String rawName) {
        if (rawName == null) {
            return MASKED_EMPTY_NAME;
        }
        String name = rawName.trim();
        if (name.isEmpty()) {
            return MASKED_EMPTY_NAME;
        }
        int firstEnd = name.offsetByCodePoints(0, 1);
        return name.substring(0, firstEnd) + "*";
    }

    /**
     * 最近一段经历：按 startDate 最大选取（"YYYY-MM"/"YYYY-MM-DD" 字典序即时间序），
     * 相同再比 endDate；缺失视为最小；全部同分时保留原顺序靠前者；无经历返回 null。
     */
    private static Experience pickLatestExperience(List<Experience> experiences) {
        if (experiences == null) {
            return null;
        }
        Experience latest = null;
        for (Experience candidate : experiences) {
            if (candidate == null) {
                continue;
            }
            if (latest == null || compareRecency(candidate, latest) > 0) {
                latest = candidate;
            }
        }
        return latest;
    }

    private static int compareRecency(Experience a, Experience b) {
        int cmp = compareDateText(a.getStartDate(), b.getStartDate());
        if (cmp != 0) {
            return cmp;
        }
        return compareDateText(a.getEndDate(), b.getEndDate());
    }

    private static int compareDateText(String a, String b) {
        String na = a == null ? "" : a.trim();
        String nb = b == null ? "" : b.trim();
        return na.compareTo(nb);
    }

    /**
     * updatedAt 升序比较：可解析为时间点时按真实时刻（跨时区可比），缺失 / 不可解析视为最旧并退化为字符串比较；
     * 包内同时供推荐候选人排序复用。
     */
    static int compareUpdatedAt(String a, String b) {
        Instant ia = parseInstant(a);
        Instant ib = parseInstant(b);
        if (ia != null && ib != null) {
            return ia.compareTo(ib);
        }
        if (ia != null) {
            return 1;
        }
        if (ib != null) {
            return -1;
        }
        String na = a == null ? "" : a.trim();
        String nb = b == null ? "" : b.trim();
        return na.compareTo(nb);
    }

    private static Instant parseInstant(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ex) {
            try {
                return Instant.parse(trimmed);
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }
}
