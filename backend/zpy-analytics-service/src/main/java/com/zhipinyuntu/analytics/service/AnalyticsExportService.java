package com.zhipinyuntu.analytics.service;

import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.AuditLogItem;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 管理端报表导出（M8_CONTRACTS §4.3，ADM-ANA-03）：生成 UTF-8 BOM CSV 字节。
 *
 * <ul>
 *   <li>{@code overview}：平台运营汇总指标（{@code adminDashboard} 同口径），列 {@code 指标,数值}；</li>
 *   <li>{@code audit-logs}：操作日志明细（前 5000 条，按现有倒序，支持 logType 过滤），
 *       列 {@code 时间,类型,操作人ID,对象类型,对象ID,摘要,详情}。</li>
 * </ul>
 *
 * <p>CSV 规则：UTF-8 BOM（{@code \uFEFF}）开头；字段含逗号 / 双引号 / 换行时以双引号包裹并将内部双引号转义为
 * {@code ""}；行分隔 {@code \n}。{@code audit-logs} 的文本列（类型 / 对象类型 / 摘要 / 详情）在转义前做
 * 公式注入中和：以 {@code = + - @ \\t \\r} 开头的值前置单引号 {@code '}（overview 指标行不受影响）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class AnalyticsExportService {

    /** 审计日志导出上限（M8_CONTRACTS §4.3：前 5000 条倒序）。 */
    static final int AUDIT_LOG_EXPORT_LIMIT = 5000;
    /** 汇总报表表头。 */
    static final String OVERVIEW_HEADER = "指标,数值";
    /** 操作日志明细表头。 */
    static final String AUDIT_LOG_HEADER = "时间,类型,操作人ID,对象类型,对象ID,摘要,详情";
    /** UTF-8 BOM。 */
    static final char BOM = '\uFEFF';
    /** 文件名时间戳（Asia/Shanghai）。 */
    private static final DateTimeFormatter FILE_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(AnalyticsService.ZONE);
    /** CSV 时间列格式（ISO-8601 带时区偏移）。 */
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final AnalyticsService analyticsService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Autowired
    public AnalyticsExportService(AnalyticsService analyticsService, AuditLogService auditLogService) {
        this(analyticsService, auditLogService, Clock.system(AnalyticsService.ZONE));
    }

    /**
     * 可注入时钟的构造（供单测固定文件名时间戳）。
     */
    AnalyticsExportService(AnalyticsService analyticsService, AuditLogService auditLogService, Clock clock) {
        this.analyticsService = analyticsService;
        this.auditLogService = auditLogService;
        this.clock = clock;
    }

    /**
     * 汇总报表（{@code zpy-overview-<yyyyMMdd-HHmmss>.csv}）。
     */
    public CsvFile exportOverview() {
        AdminDashboardResponse dashboard = analyticsService.adminDashboard();
        StringBuilder sb = new StringBuilder();
        appendHeaderRow(sb, OVERVIEW_HEADER);

        AdminDashboardResponse.Users users = dashboard.users();
        appendRow(sb, "users.seekers", users.seekers());
        appendRow(sb, "users.hrs", users.hrs());
        appendRow(sb, "users.admins", users.admins());

        AdminDashboardResponse.Companies companies = dashboard.companies();
        appendRow(sb, "companies.total", companies.total());
        appendRow(sb, "companies.approved", companies.approved());
        appendRow(sb, "companies.reviewing", companies.reviewing());
        appendRow(sb, "companies.rejected", companies.rejected());

        appendRow(sb, "jobs.total", dashboard.jobs().total());
        appendRow(sb, "jobs.published", dashboard.jobs().published());
        appendRow(sb, "jobs.reviewing", dashboard.jobs().reviewing());
        appendRow(sb, "jobs.paused", dashboard.jobs().paused());
        appendRow(sb, "jobs.offline", dashboard.jobs().offline());

        AdminDashboardResponse.Applications applications = dashboard.applications();
        appendRow(sb, "applications.total", applications.total());
        if (applications.statusCounts() != null) {
            for (Map.Entry<String, Long> entry : applications.statusCounts().entrySet()) {
                if (entry.getKey() != null) {
                    appendRow(sb, "applications.status." + entry.getKey(),
                            entry.getValue() == null ? 0L : entry.getValue());
                }
            }
        }

        appendRow(sb, "interviews.total", dashboard.interviews().total());
        appendRow(sb, "interviews.completed", dashboard.interviews().completed());

        appendRow(sb, "offers.total", dashboard.offers().total());
        appendRow(sb, "offers.accepted", dashboard.offers().accepted());
        appendRow(sb, "offers.declined", dashboard.offers().declined());
        appendRow(sb, "offers.expired", dashboard.offers().expired());

        appendRow(sb, "hub.done", dashboard.hub().done());
        appendRow(sb, "hub.failed", dashboard.hub().failed());
        appendRow(sb, "hub.failRate", String.valueOf(dashboard.hub().failRate()));

        if (dashboard.trend() != null) {
            for (AdminDashboardResponse.TrendPoint point : dashboard.trend()) {
                if (point == null || point.date() == null) {
                    continue;
                }
                appendRow(sb, "trend." + point.date() + ".applications", point.applications());
                appendRow(sb, "trend." + point.date() + ".jobs", point.jobs());
            }
        }
        return new CsvFile("zpy-overview-" + timestamp() + ".csv", withBom(sb));
    }

    /**
     * 操作日志明细（{@code zpy-audit-logs-<yyyyMMdd-HHmmss>.csv}）：logType 校验同 audit-logs（非法 10002），
     * 取前 5000 条（按现有倒序）。
     */
    public CsvFile exportAuditLogs(String logType) {
        List<AuditLogItem> items = auditLogService.listAuditLogsForExport(logType, AUDIT_LOG_EXPORT_LIMIT);
        StringBuilder sb = new StringBuilder();
        appendHeaderRow(sb, AUDIT_LOG_HEADER);
        for (AuditLogItem item : items) {
            if (item == null) {
                continue;
            }
            ArrayList<String> cells = new ArrayList<>(7);
            cells.add(item.createdAt() == null ? "" : TIME_FMT.format(item.createdAt()));
            cells.add(neutralizeFormula(nullToEmpty(item.logType())));
            cells.add(item.actorId() == null ? "" : String.valueOf(item.actorId()));
            cells.add(neutralizeFormula(nullToEmpty(item.targetType())));
            cells.add(String.valueOf(item.targetId()));
            cells.add(neutralizeFormula(nullToEmpty(item.summary())));
            cells.add(neutralizeFormula(nullToEmpty(item.detail())));
            appendRow(sb, cells);
        }
        return new CsvFile("zpy-audit-logs-" + timestamp() + ".csv", withBom(sb));
    }

    private String timestamp() {
        return FILE_TS.format(clock.instant());
    }

    private static byte[] withBom(StringBuilder sb) {
        return (BOM + sb.toString()).getBytes(StandardCharsets.UTF_8);
    }

    private static void appendRow(StringBuilder sb, String metric, long value) {
        appendRow(sb, metric, String.valueOf(value));
    }

    /**
     * 表头行：常量按逗号拆列后走与数据行一致的 {@code escapeCsv} 转义（输出与常量原文一致）。
     */
    private static void appendHeaderRow(StringBuilder sb, String header) {
        appendRow(sb, List.of(header.split(",")));
    }

    private static void appendRow(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escapeCsv(cells.get(i)));
        }
        sb.append('\n');
    }

    private static void appendRow(StringBuilder sb, String metric, String value) {
        sb.append(escapeCsv(metric)).append(',').append(escapeCsv(value)).append('\n');
    }

    /**
     * CSV 字段转义：含逗号 / 双引号 / 回车 / 换行时用双引号包裹，内部双引号翻倍；null 视为空串。
     */
    static String escapeCsv(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        boolean needsQuote = value.indexOf(',') >= 0 || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
        if (!needsQuote) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /**
     * CSV 公式注入中和（仅用于 audit-logs 文本列，overview 纯数值指标行不受影响）：
     * 以 {@code = + - @}、制表符或回车开头的值前置单引号 {@code '}；空值保持为空。
     */
    static String neutralizeFormula(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + value;
        }
        return value;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * 导出文件（文件名 + UTF-8 BOM CSV 字节）。
     */
    public record CsvFile(String filename, byte[] content) {
    }
}
