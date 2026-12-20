package com.zhipinyuntu.job.dto;

import java.util.List;

/**
 * 求职者职位推荐响应（GET /api/job/jobs/recommend，JS-JOB-01，M1_CONTRACTS §4）。
 *
 * @param items    推荐职位卡片
 * @param strategy 推荐策略：{@code INTENT_MATCH}（意向匹配）或 {@code LATEST}（最新职位）
 */
public record RecommendResponse(List<JobCard> items, String strategy) {

    /** 意向匹配策略。 */
    public static final String STRATEGY_INTENT_MATCH = "INTENT_MATCH";
    /** 最新职位策略（无简历 / 无意向 / 匹配不到时降级）。 */
    public static final String STRATEGY_LATEST = "LATEST";
}
