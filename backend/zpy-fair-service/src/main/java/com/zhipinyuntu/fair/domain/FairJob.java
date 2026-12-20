package com.zhipinyuntu.fair.domain;

import java.time.OffsetDateTime;

/**
 * 招聘会关联职位（对应 {@code fair_svc.fair_jobs}；仅 APPROVED 参展企业可关联本企业在招职位）。
 *
 * @param id        关联记录 id
 * @param fairId    招聘会 id
 * @param companyId 企业 id
 * @param jobId     职位 id（job-service）
 * @param createdAt 关联时间
 * @author zhipinyuntu
 */
public record FairJob(long id, long fairId, long companyId, long jobId, OffsetDateTime createdAt) {
}
