package com.zhipinyuntu.analytics.controller;

import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.AuditLogItem;
import com.zhipinyuntu.analytics.dto.HrDashboardResponse;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.analytics.service.AnalyticsService;
import com.zhipinyuntu.analytics.service.AuditLogService;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数据统计与 AI 洞察接口（M3_CONTRACTS §2，{@code /api/analytics}，端口 8108）。
 *
 * <ul>
 *   <li>GET {@code /hr/dashboard}：HR 招聘数据看板（本企业，经 company {@code /mine} 解析 companyId）；</li>
 *   <li>POST {@code /hr/insight}：HR AI 招聘分析洞察（取看板同口径统计数据调 AI，scope=HR）；</li>
 *   <li>GET {@code /admin/dashboard}：ADMIN 平台运营数据看板（全平台）；</li>
 *   <li>POST {@code /admin/insight}：ADMIN AI 运营分析洞察（scope=PLATFORM）；</li>
 *   <li>GET {@code /admin/audit-logs}：ADMIN 管理端操作日志聚合（M4_CONTRACTS §3.2，ADM-SYS-03）。</li>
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
    private final AuditLogService auditLogService;

    public AnalyticsController(AnalyticsService analyticsService, AuditLogService auditLogService) {
        this.analyticsService = analyticsService;
        this.auditLogService = auditLogService;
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
        Roles.requireAnyAdmin("dashboard:view", "analytics:view");
        return Result.ok(analyticsService.adminDashboard());
    }

    /**
     * ADMIN AI 运营分析洞察（PRD ADM-ANL-02；role=ADMIN）：返回 {@code {summary, highlights, suggestions}}。
     */
    @PostMapping("/admin/insight")
    public Result<InsightResponse> adminInsight() {
        Roles.requireAdmin("analytics:view");
        return Result.ok(analyticsService.adminInsight());
    }

    /**
     * ADMIN 管理端操作日志聚合（ADM-SYS-03，M4_CONTRACTS §3.2；role=ADMIN）：
     * 跨表只读聚合四个来源（COMPANY_AUDIT / JOB_REVIEW / REPORT_HANDLE / USER_STATUS），
     * 按 created_at DESC 统一分页；type 空=全部（非法 10002）；page 默认 1，pageSize 默认 10 最大 100。
     */
    @GetMapping("/admin/audit-logs")
    public Result<PageResult<AuditLogItem>> auditLogs(
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin("log:view");
        return Result.ok(auditLogService.listAuditLogs(type, page, pageSize));
    }
}
