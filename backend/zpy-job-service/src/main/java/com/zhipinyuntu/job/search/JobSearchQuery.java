package com.zhipinyuntu.job.search;

/**
 * 公开职位搜索查询条件（GET /api/job/jobs/search，M1_CONTRACTS §4）。
 *
 * @param keyword    关键词（title^3 / description / companyName multi_match）
 * @param city       城市精确过滤
 * @param category   职位类别精确过滤
 * @param workType   工作类型精确过滤
 * @param salaryMin  期望薪资下限（职位 salary_max ≥ salaryMin）
 * @param salaryMax  期望薪资上限（职位 salary_min ≤ salaryMax）
 * @param experience 经验要求精确过滤
 * @param education  学历要求精确过滤
 * @param sort       排序：{@code latest}（默认，createdAt desc）或 {@code relevance}（_score desc）
 * @param page       页码（从 1 起，已归一）
 * @param pageSize   每页条数（已归一）
 */
public record JobSearchQuery(
        String keyword,
        String city,
        String category,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        String experience,
        String education,
        String sort,
        int page,
        int pageSize) {

    /** 排序：最新发布。 */
    public static final String SORT_LATEST = "latest";
    /** 排序：相关度。 */
    public static final String SORT_RELEVANCE = "relevance";
}
