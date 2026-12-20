package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.JobCard;
import com.zhipinyuntu.job.dto.JobPublicDetailResponse;
import com.zhipinyuntu.job.dto.RecommendResponse;
import com.zhipinyuntu.job.service.JobQueryService;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 求职者公开职位接口（JS-JOB-01 ~ JS-JOB-03，M1_CONTRACTS §4 `/api/job/jobs`）。
 *
 * <p>搜索与详情标注 {@link PublicApi} 免登录；推荐要求 role=SEEKER（不符合 20003）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job/jobs")
public class JobPublicController {

    private final JobQueryService jobQueryService;

    public JobPublicController(JobQueryService jobQueryService) {
        this.jobQueryService = jobQueryService;
    }

    /**
     * 公开职位搜索（JS-JOB-02）：ES 查询 status=PUBLISHED；keyword 对 title^3/description/companyName multi_match；
     * city/category/workType/experience/education 精确过滤；salaryMin/salaryMax 区间过滤（面议保留）；
     * sort=latest（默认）/ relevance；ES 不可用回退 PG。
     */
    @PublicApi
    @GetMapping("/search")
    public Result<PageResult<JobCard>> search(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "city", required = false) String city,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "workType", required = false) String workType,
            @RequestParam(value = "salaryMin", required = false) Integer salaryMin,
            @RequestParam(value = "salaryMax", required = false) Integer salaryMax,
            @RequestParam(value = "experience", required = false) String experience,
            @RequestParam(value = "education", required = false) String education,
            @RequestParam(value = "sort", required = false, defaultValue = "latest") String sort,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        return Result.ok(jobQueryService.search(keyword, city, category, workType, salaryMin, salaryMax,
                experience, education, sort, page, pageSize));
    }

    /**
     * 求职者职位推荐（JS-JOB-01）：SEEKER；意向匹配（strategy=INTENT_MATCH）或最新职位（strategy=LATEST）。
     */
    @GetMapping("/recommend")
    public Result<RecommendResponse> recommend(
            @RequestParam(value = "limit", required = false, defaultValue = "10") int limit,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireSeeker();
        return Result.ok(jobQueryService.recommend(authorization, limit));
    }

    /**
     * 公开职位详情（JS-JOB-03）：仅 PUBLISHED 可见（否则 40002；不存在 40010）；Redis 缓存 120s；浏览数 +1。
     */
    @PublicApi
    @GetMapping("/{id}")
    public Result<JobPublicDetailResponse> detail(@PathVariable("id") long id) {
        return Result.ok(jobQueryService.getPublicDetail(id));
    }
}
