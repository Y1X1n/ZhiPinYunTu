package com.zhipinyuntu.analytics.controller;

import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.HrDashboardResponse;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.analytics.service.AnalyticsService;
import com.zhipinyuntu.common.result.Result;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数据统计与 AI 洞察接口（M3_CONTRACTS §2，{@code /api/analytics}，端口 8108）。
 *
 * <ul>
 *   <li>GET {@code /hr/dashboard}：HR 招聘数据看板（本企业，经 company {@code /mine} 解析 companyId）；</li>
 *   <li>POST {@code /hr/insight}：HR AI 招聘分析洞察（取看板同口径统计数据调 AI，scope=HR）；</li>
 *   <li>GET {@code /admin/dashboard}：ADMIN 平台运营数据看板（全平台）；</li>
 *   <li>POST {@code /admin/insight}：ADMIN AI 运营分析洞察（scope=PLATFORM）。</li>
 * </ul>
 *
 * <p>鉴权：无 Token 由 {@code AuthInterceptor} 返回 401；角色不符返回 20003；AI 调用失败 50001 / 60003。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {

    private final AnalyticsService analyticsService;

    public AnalyticsController(AnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    /**
     * HR 招聘数据看板（PRD HR-ANL-01；role=HR）。
     */
    @GetMapping("/hr/dashboard")
    public Result<HrDashboardResponse> hrDashboard(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        return Result.ok(analyticsService.hrDashboard(authorization));
    }

    /**
     * HR AI 招聘分析洞察（PRD HR-ANL-02；role=HR）：取看板同口径统计数据调 AI，返回 {@code {summary, highlights, suggestions}}。
     */
    @PostMapping("/hr/insight")
    public Result<InsightResponse> hrInsight(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        return Result.ok(analyticsService.hrInsight(authorization));
    }

    /**
     * ADMIN 平台运营数据看板（PRD ADM-ANL-01；role=ADMIN）。
     */
    @GetMapping("/admin/dashboard")
    public Result<AdminDashboardResponse> adminDashboard() {
        Roles.requireAdmin();
        return Result.ok(analyticsService.adminDashboard());
    }

    /**
     * ADMIN AI 运营分析洞察（PRD ADM-ANL-02；role=ADMIN）：返回 {@code {summary, highlights, suggestions}}。
     */
    @PostMapping("/admin/insight")
    public Result<InsightResponse> adminInsight() {
        Roles.requireAdmin();
        return Result.ok(analyticsService.adminInsight());
    }
}
