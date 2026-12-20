package com.zhipinyuntu.resume.dto;

import java.util.List;

/**
 * 推荐候选人响应（M5_CONTRACTS §2 {@code GET /api/resume/talent/recommend}，HR-CAND-07 规则版）。
 *
 * <p>items 仅输出脱敏摘要（姓名保留首字 + {@code *}，同人才搜索），<b>绝不包含</b>手机号 / 邮箱 /
 * 自我评价 / 完整经历描述等敏感字段；每条附带命中关键词数 {@code matchCount} 与命中技能 / 关键词
 * {@code matchedSkills}（保留原文大小写，去重，最多 10 个）。</p>
 *
 * @param jobId    职位 id
 * @param jobTitle 职位名称
 * @param keywords 从职位画像 / 名称 / 类别提取的关键词（去重，最多 30 个）
 * @param items    匹配的开放简历（仅 matchCount &gt; 0），按 matchCount DESC、updatedAt DESC 排序
 * @author zhipinyuntu
 */
public record TalentRecommendResponse(
        long jobId,
        String jobTitle,
        List<String> keywords,
        List<Item> items) {

    /**
     * 单条推荐结果（在人才搜索脱敏摘要基础上增加 matchedSkills / matchCount）。
     *
     * @param resumeId          简历 id
     * @param name              脱敏姓名（保留首字 + {@code *}；原名为空时为 {@code "求*"}）
     * @param expectedCity      期望城市
     * @param expectedCategory  期望职位类别
     * @param expectedSalaryMin 期望薪资下限
     * @param expectedSalaryMax 期望薪资上限
     * @param workType          工作类型
     * @param skills            技能列表（简历原文）
     * @param latestExperience  最近一段经历（无经历时为 {@code null}）
     * @param updatedAt         更新时间
     * @param matchedSkills     命中的技能 / 关键词（优先取简历 skills 原文，去重，最多 10 个）
     * @param matchCount        命中的关键词个数（去重计数）
     */
    public record Item(
            String resumeId,
            String name,
            String expectedCity,
            String expectedCategory,
            Integer expectedSalaryMin,
            Integer expectedSalaryMax,
            String workType,
            List<String> skills,
            TalentSummary.LatestExperience latestExperience,
            String updatedAt,
            List<String> matchedSkills,
            int matchCount) {
    }
}
