package com.zhipinyuntu.analytics.controller;

import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.AuditLogItem;
import com.zhipinyuntu.analytics.dto.ForecastResponse;
import com.zhipinyuntu.analytics.dto.HrDashboardResponse;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.analytics.service.AnalyticsExportService;
import com.zhipinyuntu.analytics.service.AnalyticsService;
import com.zhipinyuntu.analytics.service.AuditLogService;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数据统计、AI 洞察 / 预测与报表导出接口（M3_CONTRACTS §2 / M8_CONTRACTS §4，{@code /api/analytics}，端口 8108）。
 *
 * <ul>
 *   <li>GET {@code /hr/dashboard}：HR 招聘数据看板（本企业，经 company {@code /mine} 解析 companyId）；</li>
 *   <li>POST {@code /hr/insight}：HR AI 招聘分析洞察（取看板同口径统计数据调 AI，scope=HR）；</li>
 *   <li>POST {@code /hr/forecast}：HR AI 趋势预测（M8 §4.2，scope=HR，返回 AI 响应原样）；</li>
 *   <li>GET {@code /admin/dashboard}：ADMIN 平台运营数据看板（全平台）；</li>
 *   <li>POST {@code /admin/insight}：ADMIN AI 运营分析洞察（scope=PLATFORM）；</li>
 *   <li>POST {@code /admin/forecast}：ADMIN 平台 AI 趋势预测（M8 §4.2，权限 analytics:view）；</li>
 *   <li>GET {@code /admin/audit-logs}：ADMIN 管理端操作日志聚合（M4_CONTRACTS §3.2，ADM-SYS-03）；</li>
 *   <li>GET {@code /admin/export}：ADMIN 报表导出 CSV（M8 §4.3：overview 需 analytics:view / audit-logs 需 log:view）。</li>
 * </ul>
 *
 * <p>鉴权：无 Token 由 {@code AuthInterceptor} 返回 401；角色不符返回 20003；AI 调用失败 50001 / 60003。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {

    /** 导出 CSV Content-Type（M8_CONTRACTS §4.3）。 */
    static final String CSV_CONTENT_TYPE = "text/csv; charset=utf-8";

    private final AnalyticsService analyticsService;
    private final AuditLogService auditLogService;
    private final AnalyticsExportService exportService;

    public AnalyticsController(AnalyticsService analyticsService, AuditLogService auditLogService,
                               AnalyticsExportService exportService) {
        this.analyticsService = analyticsService;
        this.auditLogService = auditLogService;
        this.exportService = exportService;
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
     * HR AI 趋势预测（M8 §4.2 / HR-ANA-03；role=HR）：取真实统计（看板 + 近 30 天趋势等）调 AI（scope=HR），
     * 返回 AI 预测响应原样 {@code {summary, demandTrend, recruitmentDifficulty, timeToHire, supplyGap, risks, actions}}。
     */
    @PostMapping("/hr/forecast")
    public Result<ForecastResponse> hrForecast(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Roles.requireHr();
        return Result.ok(analyticsService.hrForecast(authorization));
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
     * ADMIN 平台 AI 趋势预测（M8 §4.2 / AI-ANL-02；ADMIN + 权限 analytics:view）：
     * 取真实平台统计调 AI（scope=PLATFORM），返回 AI 预测响应原样。
     */
    @PostMapping("/admin/forecast")
    public Result<ForecastResponse> adminForecast() {
        Roles.requireAdmin("analytics:view");
        return Result.ok(analyticsService.adminForecast());
    }

    /**
     * ADMIN 管理端操作日志聚合（ADM-SYS-03，M4_CONTRACTS §3.2 / M8 §4.1；role=ADMIN + 权限 log:view）：
     * 跨表只读聚合七个来源（COMPANY_AUDIT / JOB_REVIEW / REPORT_HANDLE / USER_STATUS / USER_WARN / ADMIN_OP / TALENT_AUDIT），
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

    /**
     * ADMIN 报表导出（M8 §4.3 / ADM-ANA-03）：返回 UTF-8 BOM CSV 字节附件。
     * <ul>
     *   <li>{@code type=overview}：需权限 analytics:view，汇总指标报表（列 {@code 指标,数值}）；</li>
     *   <li>{@code type=audit-logs}：需权限 log:view，操作日志明细（前 5000 条倒序，可选 {@code logType} 过滤）；</li>
     *   <li>非法 type → 10002。</li>
     * </ul>
     */
    @GetMapping("/admin/export")
    public ResponseEntity<byte[]> export(
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "logType", required = false) String logType) {
        Roles.requireAdmin();
        String normalized = type == null ? "" : type.trim();
        AnalyticsExportService.CsvFile file = switch (normalized) {
            case "overview" -> {
                Roles.requireAdmin("analytics:view");
                yield exportService.exportOverview();
            }
            case "audit-logs" -> {
                Roles.requireAdmin("log:view");
                yield exportService.exportAuditLogs(logType);
            }
            default -> throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "导出类型仅支持 overview / audit-logs");
        };
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(CSV_CONTENT_TYPE));
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.filename()).build().toString());
        return new ResponseEntity<>(file.content(), headers, HttpStatus.OK);
    }
}
