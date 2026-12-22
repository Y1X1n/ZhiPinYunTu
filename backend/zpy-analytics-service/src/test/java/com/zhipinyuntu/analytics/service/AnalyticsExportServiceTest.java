package com.zhipinyuntu.analytics.service;

import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.AuditLogItem;
import com.zhipinyuntu.analytics.dto.JobStats;
import com.zhipinyuntu.analytics.dto.OfferStats;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AnalyticsExportService 单测（M8 §4.3）：UTF-8 BOM、表头、overview 指标行集合、字段转义（逗号 / 引号 / 换行）、
 * audit-logs 列与 logType 透传 / 非法类型 10002、文件名时间戳（Asia/Shanghai）。
 */
@ExtendWith(MockitoExtension.class)
class AnalyticsExportServiceTest {

    private static final Instant FIXED = Instant.parse("2026-12-21T02:15:30Z");

    @Mock
    private AnalyticsService analyticsService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private AnalyticsRepository repository;

    private AnalyticsExportService service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(FIXED, ZoneId.of("Asia/Shanghai"));
        service = new AnalyticsExportService(analyticsService, auditLogService, clock);
    }

    private static AdminDashboardResponse dashboard() {
        Map<String, Long> statusCounts = new LinkedHashMap<>();
        statusCounts.put("SUBMITTED", 5L);
        statusCounts.put("ACCEPTED", 2L);
        return new AdminDashboardResponse(
                new AdminDashboardResponse.Users(20, 9, 1),
                new AdminDashboardResponse.Companies(8, 4, 1, 1),
                new JobStats(12, 6, 1, 1, 2),
                new AdminDashboardResponse.Applications(7, statusCounts),
                new AdminDashboardResponse.Interviews(6, 4),
                new OfferStats(5, 2, 1, 1, 1),
                new AdminDashboardResponse.Hub(8, 2, 1, 3, 20.0),
                List.of(new AdminDashboardResponse.TrendPoint("2026-12-20", 3, 1),
                        new AdminDashboardResponse.TrendPoint("2026-12-21", 2, 0)));
    }

    private static String text(AnalyticsExportService.CsvFile file) {
        return new String(file.content(), StandardCharsets.UTF_8);
    }

    @Test
    void exportOverview_writesBomHeaderFilenameAndAllMetricRows() {
        when(analyticsService.adminDashboard()).thenReturn(dashboard());

        AnalyticsExportService.CsvFile file = service.exportOverview();

        assertThat(file.filename()).isEqualTo("zpy-overview-20261221-101530.csv");
        assertThat(file.content()[0]).isEqualTo((byte) 0xEF);
        assertThat(file.content()[1]).isEqualTo((byte) 0xBB);
        assertThat(file.content()[2]).isEqualTo((byte) 0xBF);

        String content = text(file);
        assertThat(content).startsWith("\uFEFF指标,数值\n");
        assertThat(content.split("\n")).containsExactly(
                "\uFEFF指标,数值",
                "users.seekers,20",
                "users.hrs,9",
                "users.admins,1",
                "companies.total,8",
                "companies.approved,4",
                "companies.reviewing,1",
                "companies.rejected,1",
                "jobs.total,12",
                "jobs.published,6",
                "jobs.reviewing,1",
                "jobs.paused,1",
                "jobs.offline,2",
                "applications.total,7",
                "applications.status.SUBMITTED,5",
                "applications.status.ACCEPTED,2",
                "interviews.total,6",
                "interviews.completed,4",
                "offers.total,5",
                "offers.accepted,2",
                "offers.declined,1",
                "offers.expired,1",
                "hub.done,8",
                "hub.failed,2",
                "hub.failRate,20.0",
                "trend.2026-12-20.applications,3",
                "trend.2026-12-20.jobs,1",
                "trend.2026-12-21.applications,2",
                "trend.2026-12-21.jobs,0");
    }

    @Test
    void exportAuditLogs_writesHeaderRowsWithEscapingAndBom() {
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-12-21T10:15:00+08:00");
        AuditLogItem warn = new AuditLogItem("USER_WARN-4", "USER_WARN", 1L, "USER", 44L,
                "用户警告：含\"违规\",需复核", "第一行\n第二行", createdAt);
        AuditLogItem adminOp = new AuditLogItem("ADMIN_OP-9", "ADMIN_OP", null, "SYSTEM", 0L,
                "角色权限：新建角色", null, null);
        when(auditLogService.listAuditLogsForExport("USER_WARN", 5000)).thenReturn(List.of(warn, adminOp));

        AnalyticsExportService.CsvFile file = service.exportAuditLogs("USER_WARN");

        assertThat(file.filename()).isEqualTo("zpy-audit-logs-20261221-101530.csv");
        assertThat(file.content()[0]).isEqualTo((byte) 0xEF);
        assertThat(file.content()[1]).isEqualTo((byte) 0xBB);
        assertThat(file.content()[2]).isEqualTo((byte) 0xBF);

        String content = text(file);
        String[] lines = content.split("\n");
        assertThat(lines[0]).isEqualTo("\uFEFF时间,类型,操作人ID,对象类型,对象ID,摘要,详情");
        // 摘要含逗号与引号 → 双引号包裹且内部引号翻倍
        assertThat(lines[1]).isEqualTo("2026-12-21T10:15:00+08:00,USER_WARN,1,USER,44,"
                + "\"用户警告：含\"\"违规\"\",需复核\",\"第一行");
        // 详情含换行 → 引号包裹，续行保留
        assertThat(lines[2]).isEqualTo("第二行\"");
        // null 字段为空串
        assertThat(lines[3]).isEqualTo(",ADMIN_OP,,SYSTEM,0,角色权限：新建角色,");
        verify(auditLogService).listAuditLogsForExport("USER_WARN", 5000);
    }

    @Test
    void exportAuditLogs_invalidLogType_throws10002WithoutQueryingRepository() {
        AnalyticsExportService realAudit = new AnalyticsExportService(analyticsService,
                new AuditLogService(repository), Clock.fixed(FIXED, ZoneId.of("Asia/Shanghai")));

        assertThatThrownBy(() -> realAudit.exportAuditLogs("BOGUS"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(repository);
    }

    @Test
    void exportAuditLogs_limitIs5000AndBlankLogTypeMeansAll() {
        when(auditLogService.listAuditLogsForExport(null, 5000)).thenReturn(List.of());

        AnalyticsExportService.CsvFile file = service.exportAuditLogs(null);

        assertThat(text(file)).isEqualTo("\uFEFF时间,类型,操作人ID,对象类型,对象ID,摘要,详情\n");
    }

    @Test
    void exportAuditLogs_talentAuditTypePassesWhitelistAndNeutralizesFormula() {
        AnalyticsExportService realAudit = new AnalyticsExportService(analyticsService,
                new AuditLogService(repository), Clock.fixed(FIXED, ZoneId.of("Asia/Shanghai")));
        AnalyticsRepository.AuditLogRow row = new AnalyticsRepository.AuditLogRow(
                "TALENT_AUDIT", 31L, null, 12L,
                "=IMPORTXML(\"http://evil\")", "=HYPERLINK(\"http://x\")", null, null, null, null,
                Instant.parse("2026-12-21T02:00:00Z"), "INVENTORY_BATCH");
        when(repository.auditLogPage("TALENT_AUDIT", 5000, 0L)).thenReturn(List.of(row));

        String content = text(realAudit.exportAuditLogs("TALENT_AUDIT"));

        String[] lines = content.split("\n");
        assertThat(lines[0]).isEqualTo("\uFEFF时间,类型,操作人ID,对象类型,对象ID,摘要,详情");
        assertThat(lines).hasSize(2);
        assertThat(lines[1]).contains(",TALENT_AUDIT,,INVENTORY_BATCH,12,");
        assertThat(lines[1]).contains("\"'=IMPORTXML").contains("\"'=HYPERLINK");
        assertThat(lines[1]).doesNotContain(",=IMPORTXML").doesNotContain(",=HYPERLINK");
        verify(repository).auditLogPage("TALENT_AUDIT", 5000, 0L);
    }

    @Test
    void escapeCsv_followsRfc4180Rules() {
        assertThat(AnalyticsExportService.escapeCsv(null)).isEmpty();
        assertThat(AnalyticsExportService.escapeCsv("")).isEmpty();
        assertThat(AnalyticsExportService.escapeCsv("普通文本")).isEqualTo("普通文本");
        assertThat(AnalyticsExportService.escapeCsv("a,b")).isEqualTo("\"a,b\"");
        assertThat(AnalyticsExportService.escapeCsv("说\"好\"")).isEqualTo("\"说\"\"好\"\"\"");
        assertThat(AnalyticsExportService.escapeCsv("行1\n行2")).isEqualTo("\"行1\n行2\"");
        assertThat(AnalyticsExportService.escapeCsv("行1\r\n行2")).isEqualTo("\"行1\r\n行2\"");
        // escapeCsv 本身不做公式中和（overview 纯数值行不受影响）
        assertThat(AnalyticsExportService.escapeCsv("-2")).isEqualTo("-2");
        assertThat(AnalyticsExportService.escapeCsv("=1+1")).isEqualTo("=1+1");
    }

    @Test
    void neutralizeFormula_prefixesDangerousLeadingCharacters() {
        assertThat(AnalyticsExportService.neutralizeFormula(null)).isNull();
        assertThat(AnalyticsExportService.neutralizeFormula("")).isEmpty();
        assertThat(AnalyticsExportService.neutralizeFormula("普通文本")).isEqualTo("普通文本");
        assertThat(AnalyticsExportService.neutralizeFormula("=HYPERLINK(\"http://x\",\"y\")"))
                .isEqualTo("'=HYPERLINK(\"http://x\",\"y\")");
        assertThat(AnalyticsExportService.neutralizeFormula("+1")).isEqualTo("'+1");
        assertThat(AnalyticsExportService.neutralizeFormula("-2")).isEqualTo("'-2");
        assertThat(AnalyticsExportService.neutralizeFormula("@cmd")).isEqualTo("'@cmd");
        assertThat(AnalyticsExportService.neutralizeFormula("\tTAB")).isEqualTo("'\tTAB");
        assertThat(AnalyticsExportService.neutralizeFormula("\rCR")).isEqualTo("'\rCR");
        assertThat(AnalyticsExportService.neutralizeFormula("'已有引号")).isEqualTo("'已有引号");
    }

    @Test
    void exportAuditLogs_neutralizesFormulaInTextCellsThenEscapesCsv() {
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-12-21T10:15:00+08:00");
        AuditLogItem formula = new AuditLogItem("ADMIN_OP-1", "ADMIN_OP", 1L, "SYSTEM", 0L,
                "=HYPERLINK(\"http://x\",\"y\")", "@cmd", createdAt);
        AuditLogItem plusMinus = new AuditLogItem("ADMIN_OP-2", "ADMIN_OP", 2L, "SYSTEM", 0L,
                "+1", "-2", createdAt);
        AuditLogItem whitespace = new AuditLogItem("ADMIN_OP-3", "ADMIN_OP", 3L, "SYSTEM", 0L,
                "\tTAB", "\rCR", createdAt);
        when(auditLogService.listAuditLogsForExport(null, 5000))
                .thenReturn(List.of(formula, plusMinus, whitespace));

        String content = text(service.exportAuditLogs(null));

        String[] lines = content.split("\n");
        assertThat(lines[0]).isEqualTo("\uFEFF时间,类型,操作人ID,对象类型,对象ID,摘要,详情");
        // 先加 ' 前缀，再按逗号 / 引号规则包裹转义
        assertThat(lines[1]).isEqualTo("2026-12-21T10:15:00+08:00,ADMIN_OP,1,SYSTEM,0,"
                + "\"'=HYPERLINK(\"\"http://x\"\",\"\"y\"\")\",'@cmd");
        assertThat(lines[2]).isEqualTo("2026-12-21T10:15:00+08:00,ADMIN_OP,2,SYSTEM,0,'+1,'-2");
        assertThat(lines[3]).isEqualTo("2026-12-21T10:15:00+08:00,ADMIN_OP,3,SYSTEM,0,'\tTAB,\"'\rCR\"");
        assertThat(content).doesNotContain("\"=HYPERLINK").doesNotContain(",+1")
                .doesNotContain(",-2").doesNotContain(",@cmd");
    }

    @Test
    void exportOverview_negativeNumericValuesAreNotFormulaNeutralized() {
        Map<String, Long> statusCounts = new LinkedHashMap<>();
        statusCounts.put("NEG", -3L);
        AdminDashboardResponse negative = new AdminDashboardResponse(
                new AdminDashboardResponse.Users(0, 0, 0),
                new AdminDashboardResponse.Companies(0, 0, 0, 0),
                new JobStats(-5, 0, 0, 0, 0),
                new AdminDashboardResponse.Applications(-1, statusCounts),
                new AdminDashboardResponse.Interviews(0, 0),
                new OfferStats(0, 0, 0, 0, 0),
                new AdminDashboardResponse.Hub(0, 0, 0, 0, -1.0),
                List.of());
        when(analyticsService.adminDashboard()).thenReturn(negative);

        String content = text(service.exportOverview());

        assertThat(content.split("\n")).contains("jobs.total,-5", "applications.total,-1",
                "applications.status.NEG,-3", "hub.failRate,-1.0");
        assertThat(content).doesNotContain("'");
    }
}
