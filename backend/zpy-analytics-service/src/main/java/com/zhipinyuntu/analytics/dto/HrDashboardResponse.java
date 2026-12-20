package com.zhipinyuntu.analytics.dto;

import java.util.List;
import java.util.Map;

/**
 * HR 招聘数据看板（{@code GET /api/analytics/hr/dashboard}，M3_CONTRACTS §2）。
 *
 * <p>全部指标按本企业 companyId 过滤；无公司时返回全 0 指标（不报错）。</p>
 *
 * @param jobs        职位统计
 * @param applications 投递统计
 * @param interviews  面试邀约统计
 * @param offers      Offer 统计
 * @param trend       近 7 天投递趋势（含今天，缺失日补 0）
 * @param conversion  转化率（0-100，保留 1 位小数）
 * @author zhipinyuntu
 */
public record HrDashboardResponse(
        JobStats jobs,
        ApplicationStats applications,
        InterviewStats interviews,
        OfferStats offers,
        List<TrendPoint> trend,
        Conversion conversion) {

    /**
     * 投递统计。
     *
     * @param total         投递总数
     * @param statusCounts  各状态投递数（{@code {STATUS: count}}，含全部状态键）
     * @param matchDone     匹配评估完成数（match_status=DONE）
     * @param avgMatchScore 匹配评估完成投递的平均分（无则 null，保留 1 位小数）
     */
    public record ApplicationStats(long total, Map<String, Long> statusCounts, long matchDone, Double avgMatchScore) {
    }

    /**
     * 面试邀约统计（application_svc.interview_invites）。
     *
     * @param total       邀约总数
     * @param completed   已完成（status=COMPLETED）
     * @param reportReady 评估报告已生成（report_ready=true）
     */
    public record InterviewStats(long total, long completed, long reportReady) {
    }

    /**
     * 招聘转化率（百分比 0-100，保留 1 位小数，分母为 0 时返回 0）。
     *
     * @param applyToInterviewRate 投递到面试邀约率 = 有邀约的投递数 / 投递总数 * 100
     * @param interviewToOfferRate 面试邀约到 Offer 率 = Offer 数 / 有邀约的投递数 * 100
     */
    public record Conversion(double applyToInterviewRate, double interviewToOfferRate) {
    }
}
