package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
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
 *   <li>推荐：取 SEEKER 默认简历意向（resume-service 不可用时静默降级）→ ES 意向匹配
 *       （意向城市 + 意向职位/技能）→ 不足补最新 → 无简历/无意向/无命中返回最新（strategy=LATEST）。</li>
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

    public JobQueryService(JobRepository jobRepository, JobSearchService jobSearchService,
                           JobCache jobCache, ResumeClient resumeClient) {
        this.jobRepository = jobRepository;
        this.jobSearchService = jobSearchService;
        this.jobCache = jobCache;
        this.resumeClient = resumeClient;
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
     * 求职者推荐（JS-JOB-01）：意图城市 + 意向职位/技能匹配；不足补最新；无简历/失败降级最新（strategy=LATEST）。
     */
    @Transactional(readOnly = true)
    public RecommendResponse recommend(String authorization, int limitParam) {
        int limit = limitParam < 1 ? DEFAULT_RECOMMEND_LIMIT : Math.min(limitParam, PageResult.MAX_PAGE_SIZE);
        Optional<ResumeClient.ResumeIntent> resume = resumeClient.fetchDefaultResumeIntent(authorization);
        if (resume.isPresent()) {
            ResumeClient.ResumeIntent intent = resume.get();
            String text = buildIntentText(intent);
            if (intent.expectedCity() != null || text != null) {
                List<JobCard> matched = jobSearchService
                        .recommend(intent.expectedCity(), text, limit)
                        .orElse(List.of());
                if (!matched.isEmpty()) {
                    List<JobCard> items = new ArrayList<>(matched);
                    if (items.size() < limit) {
                        Set<Long> existing = new HashSet<>();
                        for (JobCard card : items) {
                            existing.add(card.id());
                        }
                        items.addAll(latest(limit - items.size(), existing));
                    }
                    List<JobCard> trimmed = items.size() > limit ? items.subList(0, limit) : items;
                    return new RecommendResponse(List.copyOf(trimmed), RecommendResponse.STRATEGY_INTENT_MATCH);
                }
            }
        }
        return new RecommendResponse(latest(limit, Set.of()), RecommendResponse.STRATEGY_LATEST);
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
