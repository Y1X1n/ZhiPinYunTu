package com.zhipinyuntu.application.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.OffsetDateTime;

/**
 * 投递记录（application_svc.applications；M1_CONTRACTS §6）。
 *
 * @param id              投递 id
 * @param jobId           职位 id
 * @param companyId       企业 id（投递时固化的职位所属企业）
 * @param seekerUserId    求职者 uid
 * @param resumeId        简历 id（resume-service MongoDB _id，UUID 字符串）
 * @param resumeSnapshot  投递时固化的简历快照（JSONB）
 * @param jobTitle        投递时固化的职位名称
 * @param companyName     投递时固化的企业名称
 * @param status          投递状态（SUBMITTED / MATCHING / TO_REVIEW / ...）
 * @param source          来源（APPLY / RECOMMEND）
 * @param matchScore      匹配总分（0-100；入职者视角不可见）
 * @param matchDimensions 五维度分（JSONB：{skill, experience, education, salary, city}）
 * @param matchReason     匹配理由
 * @param matchStatus     匹配评估状态：PENDING / RUNNING / DONE / FAILED
 * @param version         乐观锁版本号
 * @param createdAt       创建时间
 * @param updatedAt       更新时间
 * @author zhipinyuntu
 */
public record Application(
        long id,
        long jobId,
        long companyId,
        long seekerUserId,
        String resumeId,
        JsonNode resumeSnapshot,
        String jobTitle,
        String companyName,
        String status,
        String source,
        Integer matchScore,
        JsonNode matchDimensions,
        String matchReason,
        String matchStatus,
        int version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    /**
     * 候选人姓名：取简历快照 {@code basic.name}；缺失返回 {@code null}。
     */
    public String seekerName() {
        if (resumeSnapshot == null || !resumeSnapshot.isObject()) {
            return null;
        }
        JsonNode name = resumeSnapshot.path("basic").path("name");
        if (name.isMissingNode() || name.isNull()) {
            return null;
        }
        String text = name.asText();
        return text == null || text.isBlank() ? null : text;
    }
}
