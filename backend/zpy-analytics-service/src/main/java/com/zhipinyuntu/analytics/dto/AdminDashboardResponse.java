package com.zhipinyuntu.analytics.dto;

import java.util.List;
import java.util.Map;

/**
 * 平台运营数据看板（{@code GET /api/analytics/admin/dashboard}，M3_CONTRACTS §2）。
 *
 * <p>只读跨 schema 统计；单表/单段查询失败时该段降级为 0/空并记日志，不整体 500。</p>
 *
 * @param users        用户统计
 * @param companies    企业统计
 * @param jobs         职位统计
 * @param applications 投递统计
 * @param interviews   面试邀约统计
 * @param offers       Offer 统计
 * @param hub          中枢任务统计
 * @param trend        近 7 天趋势（含今天，缺失日补 0）
 * @author zhipinyuntu
 */
public record AdminDashboardResponse(
        Users users,
        Companies companies,
        JobStats jobs,
        Applications applications,
        Interviews interviews,
        OfferStats offers,
        Hub hub,
        List<TrendPoint> trend) {

    /**
     * 用户统计（user_svc.users 按 role 计数）。
     *
     * @param seekers 求职者数（SEEKER）
     * @param hrs     HR 数（HR）
     * @param admins  管理员数（ADMIN）
     */
    public record Users(long seekers, long hrs, long admins) {
    }

    /**
     * 企业统计（company_svc.companies 按 cert_status 计数）。
     *
     * @param total     企业总数（含 DRAFT）
     * @param approved  已认证（APPROVED）
     * @param reviewing 审核中（REVIEWING）
     * @param rejected  已驳回（REJECTED）
     */
    public record Companies(long total, long approved, long reviewing, long rejected) {
    }

    /**
     * 投递统计。
     *
     * @param total        投递总数
     * @param statusCounts 各状态投递数（{@code {STATUS: count}}，含全部状态键）
     */
    public record Applications(long total, Map<String, Long> statusCounts) {
    }

    /**
     * 面试邀约统计（全平台）。
     *
     * @param total     邀约总数
     * @param completed 已完成（status=COMPLETED）
     */
    public record Interviews(long total, long completed) {
    }

    /**
     * 中枢任务统计（hub_svc.hub_tasks 按 status 计数）。
     *
     * @param done     已完成（DONE）
     * @param failed   失败（FAILED）
     * @param running  执行中（RUNNING）
     * @param pending  待执行（PENDING）
     * @param failRate 失败率（百分比 0-100，保留 1 位小数；分母 = done + failed，分母为 0 时返回 0）
     */
    public record Hub(long done, long failed, long running, long pending, double failRate) {
    }

    /**
     * 近 7 天趋势点（平台）。
     *
     * @param date         日期（Asia/Shanghai，{@code YYYY-MM-DD}）
     * @param applications 当日新增投递数
     * @param jobs         当日新增职位数
     */
    public record TrendPoint(String date, long applications, long jobs) {
    }
}
