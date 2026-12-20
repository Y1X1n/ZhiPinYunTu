package com.zhipinyuntu.resume.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 职位快照（job-service 内部接口 {@code GET /api/job/internal/jobs/{id}} 返回的 data；M5_CONTRACTS §2）。
 *
 * @param id               职位 id
 * @param hrUserId         发布者 HR uid
 * @param companyId        企业 id
 * @param companyName      企业名称
 * @param title            职位名称
 * @param description      职位描述
 * @param profile          岗位画像 JSON（{@code {skills[], dimensions[], summary}}）
 * @param city             工作城市
 * @param category         职位类别
 * @param workType         工作类型
 * @param salaryMin        薪资下限
 * @param salaryMax        薪资上限
 * @param salaryNegotiable 是否面议
 * @param experience       经验要求
 * @param education        学历要求
 * @param status           职位状态（仅 {@code PUBLISHED} 可推荐）
 * @author zhipinyuntu
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record JobSnapshot(
        Long id,
        Long hrUserId,
        Long companyId,
        String companyName,
        String title,
        String description,
        JsonNode profile,
        String city,
        String category,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        Boolean salaryNegotiable,
        String experience,
        String education,
        String status) {
}
