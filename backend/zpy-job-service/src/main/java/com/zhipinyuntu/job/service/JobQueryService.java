package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiVectorClient;
import com.zhipinyuntu.job.client.ResumeClient;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.JobCard;
import com.zhipinyuntu.job.dto.JobPublicDetailResponse;
import com.zhipinyuntu.job.dto.RecommendResponse;
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.search.JobSearchQuery;
import com.zhipinyuntu.job.search.JobSearchService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 求职者公开侧职位查询（JS-JOB-01 ~ JS-JOB-03，M1_CONTRACTS §4）：搜索、详情（Redis 缓存）、推荐。
 *
 * <ul>
 *   <li>搜索：ES（仅 PUBLISHED）优先，ES 不可用时回退 PostgreSQL 简单查询（同结构 JobCard）；</li>
 *   <li>详情：仅 PUBLISHED 可见（否则 40002；不存在 40010）；Redis 缓存 {@code zpy:job:detail:{id}} TTL 120s；
 *       每次访问浏览数 +1（DB 直接更新，命中缓存时同步最新浏览数到缓存与响应）；</li>
 *   <li>推荐：取 SEEKER 默认简历意向（resume-service 不可用时静默降级）→ 混合召回（M8_CONTRACTS §5.3）：
 *       语义向量命中（按相似度顺序取 PUBLISHED 卡片）→ 既有意向/ES 匹配（去重）→ 最新职位补齐；
 *       有向量命中 strategy=VECTOR_MATCH，否则维持 INTENT_MATCH / LATEST；无简历 / 向量失败时行为与既有完全一致。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class JobQueryService {

    /** 推荐默认条数。 */
    static final int DEFAULT_RECOMMEND_LIMIT = 10;

    private final JobRepository jobRepository;
    private final JobSearchService jobSearchService;
    private final JobCache jobCache;
    private final ResumeClient resumeClient;
    private final AiVectorClient aiVectorClient;

    public JobQueryService(JobRepository jobRepository, JobSearchService jobSearchService,
                           JobCache jobCache, ResumeClient resumeClient, AiVectorClient aiVectorClient) {
        this.jobRepository = jobRepository;
        this.jobSearchService = jobSearchService;
        this.jobCache = jobCache;
        this.resumeClient = resumeClient;
        this.aiVectorClient = aiVectorClient;
    }

    /**
     * 公开职位搜索（JS-JOB-02）：ES bool 查询（status=PUBLISHED 过滤 + keyword multi_match + 精确 term + 薪资区间），
     * ES 异常时回退 PG 简单查询，返回同结构 {@link JobCard}。
     */
    @Transactional(readOnly = true)
    public PageResult<JobCard> search(String keyword, String city, String category, String workType,
                                      Integer salaryMin, Integer salaryMax, String experience, String education,
                                      String sortParam, int pageParam, int pageSizeParam) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        String sort = JobSearchQuery.SORT_RELEVANCE.equalsIgnoreCase(sortParam == null ? "" : sortParam.trim())
                ? JobSearchQuery.SORT_RELEVANCE : JobSearchQuery.SORT_LATEST;
        JobSearchQuery query = new JobSearchQuery(trimToNull(keyword), trimToNull(city), trimToNull(category),
                trimToNull(workType), salaryMin, salaryMax, trimToNull(experience), trimToNull(education),
                sort, page, pageSize);
        Optional<JobSearchService.SearchPage> esResult = jobSearchService.search(query);
        if (esResult.isPresent()) {
            return PageResult.of(esResult.get().total(), page, pageSize, esResult.get().items());
        }
        long total = jobRepository.countPublishedFallback(query);
        List<JobCard> items = total == 0
                ? List.of()
                : jobRepository.listPublishedFallback(query, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 公开职位详情（JS-JOB-03）：仅 PUBLISHED 可见；Redis 缓存 120s；浏览数 +1。
     */
    public JobPublicDetailResponse getPublicDetail(long id) {
        Optional<JobPublicDetailResponse> cached = jobCache.get(id);
        if (cached.isPresent()) {
            JobPublicDetailResponse current = cached.get();
            if (JobStatus.PUBLISHED.name().equals(current.status())) {
                int viewCount = jobRepository.incrementViewCount(id).orElse(current.viewCount());
                JobPublicDetailResponse fresh = current.withViewCount(viewCount);
                jobCache.put(id, fresh);
                return fresh;
            }
            // 缓存内容非 PUBLISHED（理论上状态变更已失效缓存）：失效并回源校验
            jobCache.evict(id);
        }
        Job job = jobRepository.findById(id)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
        if (job.status() != JobStatus.PUBLISHED) {
            throw new BizException(CommonErrorCode.JOB_OFFLINE);
        }
        int viewCount = jobRepository.incrementViewCount(id).orElse(job.viewCount());
        JobPublicDetailResponse detail = JobPublicDetailResponse.from(job, viewCount);
        jobCache.put(id, detail);
        return detail;
    }

    /**
     * 求职者推荐（JS-JOB-01 + M8_CONTRACTS §5.3 混合召回）：
     * 向量命中（按相似度顺序取 PUBLISHED 卡片）→ 既有意向/ES 匹配（去重）→ 最新职位补齐到 limit；
     * 有向量命中 strategy=VECTOR_MATCH，否则维持 INTENT_MATCH / LATEST；无简历或向量失败时行为与现状一致。
     *
     * <p>刻意不加 {@code @Transactional}：方法只读非原子，内部包含外部 HTTP（resume-service / AI 向量服务）+
     * ES + DB 查询，无需事务；避免外部调用期间长时间占用 Hikari 连接。</p>
     */
    public RecommendResponse recommend(String authorization, int limitParam) {
        int limit = limitParam < 1 ? DEFAULT_RECOMMEND_LIMIT : Math.min(limitParam, PageResult.MAX_PAGE_SIZE);
        Optional<ResumeClient.ResumeIntent> resume = resumeClient.fetchDefaultResumeIntent(authorization);
        if (resume.isEmpty()) {
            return new RecommendResponse(latest(limit, Set.of()), RecommendResponse.STRATEGY_LATEST);
        }
        ResumeClient.ResumeIntent intent = resume.get();
        // 1) 语义向量召回（失败 / 无命中返回空列表，不影响后续既有逻辑）
        List<JobCard> vectorHits = vectorHits(intent, limit);
        List<JobCard> items = new ArrayList<>();
        Set<Long> existing = new HashSet<>();
        appendUnique(items, existing, vectorHits);
        // 2) 既有意向 / ES 匹配（去重）
        String text = buildIntentText(intent);
        boolean intentMatched = false;
        if (intent.expectedCity() != null || text != null) {
            List<JobCard> matched = jobSearchService
                    .recommend(intent.expectedCity(), text, limit)
                    .orElse(List.of());
            if (!matched.isEmpty()) {
                intentMatched = true;
                appendUnique(items, existing, matched);
            }
        }
        boolean hasVector = !vectorHits.isEmpty();
        if (!hasVector && !intentMatched) {
            return new RecommendResponse(latest(limit, Set.of()), RecommendResponse.STRATEGY_LATEST);
        }
        // 3) 最新职位补齐到 limit
        if (items.size() < limit) {
            appendUnique(items, existing, latest(limit - items.size(), existing));
        }
        List<JobCard> trimmed = items.size() > limit ? items.subList(0, limit) : items;
        String strategy = hasVector
                ? RecommendResponse.STRATEGY_VECTOR_MATCH : RecommendResponse.STRATEGY_INTENT_MATCH;
        return new RecommendResponse(List.copyOf(trimmed), strategy);
    }

    /**
     * 语义向量召回：仅当简历携带向量查询信息（resumeId / profileText）时调用 AI，
     * 命中后按返回顺序取 PUBLISHED 卡片；任何异常降级为空列表。
     */
    private List<JobCard> vectorHits(ResumeClient.ResumeIntent intent, int limit) {
        try {
            boolean hasQueryId = intent.resumeId() != null && !intent.resumeId().isBlank();
            boolean hasProfileText = intent.profileText() != null && !intent.profileText().isBlank();
            if (!hasQueryId && !hasProfileText) {
                return List.of();
            }
            int topK = Math.min(limit * 2, 30);
            List<Long> ids = aiVectorClient.recommendJobs(intent.resumeId(), intent.profileText(),
                    intent.expectedCity(), topK);
            if (ids == null || ids.isEmpty()) {
                return List.of();
            }
            List<Long> distinct = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            for (Long id : ids) {
                if (id != null && seen.add(id)) {
                    distinct.add(id);
                }
            }
            if (distinct.isEmpty()) {
                return List.of();
            }
            List<JobCard> cards = jobRepository.listPublishedByIds(distinct);
            return cards == null ? List.of() : cards;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static void appendUnique(List<JobCard> target, Set<Long> existing, List<JobCard> candidates) {
        if (candidates == null) {
            return;
        }
        for (JobCard card : candidates) {
            if (card != null && existing.add(card.id())) {
                target.add(card);
            }
        }
    }

    /**
     * 最新已发布职位（ES latest 排序优先，ES 不可用回退 PG），排除指定 id。
     */
    private List<JobCard> latest(int limit, Set<Long> excludeIds) {
        if (limit <= 0) {
            return List.of();
        }
        int fetchSize = limit + excludeIds.size();
        JobSearchQuery query = new JobSearchQuery(null, null, null, null, null, null, null, null,
                JobSearchQuery.SORT_LATEST, 1, fetchSize);
        Optional<JobSearchService.SearchPage> esResult = jobSearchService.search(query);
        List<JobCard> candidates = esResult
                .map(JobSearchService.SearchPage::items)
                .orElseGet(() -> jobRepository.listPublishedLatest(fetchSize));
        List<JobCard> result = new ArrayList<>();
        for (JobCard card : candidates) {
            if (excludeIds.contains(card.id())) {
                continue;
            }
            result.add(card);
            if (result.size() >= limit) {
                break;
            }
        }
        return result;
    }

    /**
     * 推荐匹配文本：意向职位 + 技能（空格分隔）；均为空返回 null。
     */
    static String buildIntentText(ResumeClient.ResumeIntent intent) {
        StringBuilder sb = new StringBuilder();
        if (intent.expectedCategory() != null && !intent.expectedCategory().isBlank()) {
            sb.append(intent.expectedCategory().trim());
        }
        if (intent.skills() != null) {
            for (String skill : intent.skills()) {
                if (skill == null || skill.isBlank()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(skill.trim());
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
