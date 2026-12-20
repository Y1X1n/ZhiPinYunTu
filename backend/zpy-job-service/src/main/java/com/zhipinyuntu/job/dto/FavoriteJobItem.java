package com.zhipinyuntu.job.dto;

import java.time.OffsetDateTime;

/**
 * 我的收藏列表项（GET /api/job/favorites/mine，M4_CONTRACTS §1，JS-JOB-07）。
 *
 * <p>字段来自收藏记录 JOIN 职位当前数据：包含已下线 / 已暂停职位，{@code status} 原样返回；
 * {@code id} 为职位 id，{@code favoritedAt} 为收藏时间。</p>
 *
 * @param id               职位 id（jobId）
 * @param title            职位名称
 * @param companyId        公司 id
 * @param companyName      公司名称（职位快照）
 * @param city             工作城市
 * @param category         职位类别
 * @param workType         工作类型（FULL_TIME / PART_TIME / INTERNSHIP ...）
 * @param salaryMin        薪资下限（元/月，可空）
 * @param salaryMax        薪资上限（元/月，可空）
 * @param salaryNegotiable 是否面议
 * @param experience       经验要求
 * @param education        学历要求
 * @param status           职位当前状态（原样返回，如 PUBLISHED / OFFLINE）
 * @param favoritedAt      收藏时间
 */
public record FavoriteJobItem(
        long id,
        String title,
        long companyId,
        String companyName,
        String city,
        String category,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        boolean salaryNegotiable,
        String experience,
        String education,
        String status,
        OffsetDateTime favoritedAt) {
}
