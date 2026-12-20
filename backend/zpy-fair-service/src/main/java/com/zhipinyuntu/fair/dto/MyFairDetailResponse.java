package com.zhipinyuntu.fair.dto;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * HR 视角招聘会详情（GET /api/fair/fairs/{fairId}/my-fair，M3_CONTRACTS §1）。
 *
 * @param fair          招聘会信息（公开字段 + status）
 * @param participation 本企业报名状态（{status, rejectReason}）；未报名为 null
 * @param jobs          本企业已关联职位（jobId + job-service 快照 title/status）
 * @author zhipinyuntu
 */
public record MyFairDetailResponse(MyFairInfo fair, MyFairParticipation participation, List<MyFairJob> jobs) {

    /**
     * 招聘会信息（公开字段 + status）。
     */
    public record MyFairInfo(
            long id,
            String title,
            String type,
            OffsetDateTime startAt,
            OffsetDateTime endAt,
            String location,
            String onlineUrl,
            String description,
            String coverUrl,
            long companyCount,
            String status) {
    }

    /**
     * 本企业报名状态。
     */
    public record MyFairParticipation(String status, String rejectReason) {
    }

    /**
     * 本企业已关联职位。
     */
    public record MyFairJob(long jobId, String title, String status) {
    }
}
