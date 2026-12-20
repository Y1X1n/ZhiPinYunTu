package com.zhipinyuntu.fair.dto;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 公开招聘会详情（GET /api/fair/fairs/{id}，仅 PUBLISHED，M3_CONTRACTS §1）。
 *
 * @param id          招聘会 id
 * @param title       标题
 * @param type        类型（CAMPUS / SOCIAL）
 * @param startAt     开始时间
 * @param endAt       结束时间
 * @param location    线下地点
 * @param onlineUrl   线上链接
 * @param description 简介
 * @param coverUrl    封面地址
 * @param companies   APPROVED 参展企业
 * @param jobs        已关联且 job-service 快照 status=PUBLISHED 的职位（内部调用失败跳过，不阻塞）
 * @author zhipinyuntu
 */
public record FairDetailResponse(
        long id,
        String title,
        String type,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        String location,
        String onlineUrl,
        String description,
        String coverUrl,
        List<CompanyBrief> companies,
        List<FairJobBrief> jobs) {
}
