package com.zhipinyuntu.resume.dto;

import java.util.List;

/**
 * 人才搜索脱敏摘要（M4_CONTRACTS §2 {@code GET /api/resume/talent/search}）。
 *
 * <p><b>绝不包含</b>手机号 / 邮箱 / 完整经历 / 自我评价等敏感字段；姓名仅保留首字（如 {@code "张*"}），
 * 最近一段经历只含公司 / 职位 / 起止时间，不含经历描述。</p>
 *
 * @param resumeId          简历 id
 * @param name              脱敏姓名（保留首字 + {@code *}；原名为空时为 {@code "求*"}）
 * @param expectedCity      期望城市
 * @param expectedCategory  期望职位类别
 * @param expectedSalaryMin 期望薪资下限
 * @param expectedSalaryMax 期望薪资上限
 * @param workType          工作类型
 * @param skills            技能列表
 * @param latestExperience  最近一段经历（无经历时为 {@code null}）
 * @param updatedAt         更新时间
 * @author zhipinyuntu
 */
public record TalentSummary(
        String resumeId,
        String name,
        String expectedCity,
        String expectedCategory,
        Integer expectedSalaryMin,
        Integer expectedSalaryMax,
        String workType,
        List<String> skills,
        LatestExperience latestExperience,
        String updatedAt) {

    /**
     * 最近一段经历（仅公司 / 职位 / 起止时间，不含描述）。
     */
    public record LatestExperience(String company, String title, String startDate, String endDate) {
    }
}
