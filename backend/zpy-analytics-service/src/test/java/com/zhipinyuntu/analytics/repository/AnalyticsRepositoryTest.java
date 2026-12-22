package com.zhipinyuntu.analytics.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AnalyticsRepository 单测（Mockito 隔离 JdbcTemplate / ResultSet）：
 * 校验 HR / ADMIN 聚合 SQL 的参数（company_id）与结果行映射、分组计数合并、趋势日期行映射。
 */
@ExtendWith(MockitoExtension.class)
class AnalyticsRepositoryTest {

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private ResultSet rs;

    private AnalyticsRepository repository;

    @BeforeEach
    void setUp() {
        repository = new AnalyticsRepository(jdbcTemplate);
    }

    @Test
    void hrJobs_mapsAggregationRowAndFiltersByCompanyId() throws Exception {
        when(jdbcTemplate.queryForObject(contains("FROM job_svc.jobs"), any(RowMapper.class), eq(5L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    return mapper.mapRow(rs, 0);
                });
        when(rs.getLong("total")).thenReturn(12L);
        when(rs.getLong("published")).thenReturn(5L);
        when(rs.getLong("reviewing")).thenReturn(2L);
        when(rs.getLong("paused")).thenReturn(1L);
        when(rs.getLong("offline")).thenReturn(3L);

        AnalyticsRepository.JobStats stats = repository.hrJobs(5L);

        assertThat(stats).isEqualTo(new AnalyticsRepository.JobStats(12, 5, 2, 1, 3));
        verify(jdbcTemplate).queryForObject(contains("WHERE company_id = ?"), any(RowMapper.class), eq(5L));
    }

    @Test
    void hrApplications_mapsSummaryAndStatusCounts() throws Exception {
        when(jdbcTemplate.queryForObject(contains("avg(match_score)"), any(RowMapper.class), eq(5L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    return mapper.mapRow(rs, 0);
                });
        when(rs.getLong("total")).thenReturn(10L);
        when(rs.getLong("match_done")).thenReturn(6L);
        when(rs.getBigDecimal("avg_match_score")).thenReturn(new java.math.BigDecimal("83.456"));
        when(jdbcTemplate.query(contains("SELECT status, count(*) AS cnt"),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.KeyCount>>any(), eq(5L)))
                .thenReturn(List.of(new AnalyticsRepository.KeyCount("SUBMITTED", 4L),
                        new AnalyticsRepository.KeyCount("INTERVIEWING", 6L)));

        AnalyticsRepository.ApplicationAggregate aggregate = repository.hrApplications(5L);

        assertThat(aggregate.total()).isEqualTo(10);
        assertThat(aggregate.matchDone()).isEqualTo(6);
        assertThat(aggregate.avgMatchScore()).isEqualTo(83.456);
        assertThat(aggregate.statusCounts()).containsExactly(
                Map.entry("SUBMITTED", 4L), Map.entry("INTERVIEWING", 6L));
        verify(jdbcTemplate).query(contains("FROM application_svc.applications"),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.KeyCount>>any(), eq(5L));
    }

    @Test
    void hrInterviews_mapsTotalCompletedAndReportReady() throws Exception {
        when(jdbcTemplate.queryForObject(contains("report_ready"), any(RowMapper.class), eq(5L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    return mapper.mapRow(rs, 0);
                });
        when(rs.getLong("total")).thenReturn(5L);
        when(rs.getLong("completed")).thenReturn(3L);
        when(rs.getLong("report_ready")).thenReturn(2L);

        AnalyticsRepository.InterviewStats stats = repository.hrInterviews(5L);

        assertThat(stats).isEqualTo(new AnalyticsRepository.InterviewStats(5, 3, 2));
    }

    @Test
    void hrOffers_mapsStatusCounts() throws Exception {
        when(jdbcTemplate.queryForObject(contains("FROM application_svc.offers"), any(RowMapper.class), eq(5L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    return mapper.mapRow(rs, 0);
                });
        when(rs.getLong("total")).thenReturn(4L);
        when(rs.getLong("accepted")).thenReturn(1L);
        when(rs.getLong("declined")).thenReturn(1L);
        when(rs.getLong("expired")).thenReturn(1L);
        when(rs.getLong("sent")).thenReturn(1L);

        AnalyticsRepository.OfferStats stats = repository.hrOffers(5L);

        assertThat(stats).isEqualTo(new AnalyticsRepository.OfferStats(4, 1, 1, 1, 1));
    }

    @Test
    void hrInvitedApplications_returnsDistinctCountAndHandlesNull() {
        when(jdbcTemplate.queryForObject(contains("count(DISTINCT application_id)"), eq(Long.class), eq(5L)))
                .thenReturn(7L).thenReturn(null);

        assertThat(repository.hrInvitedApplications(5L)).isEqualTo(7L);
        assertThat(repository.hrInvitedApplications(5L)).isZero();
    }

    @Test
    void hrJobTrend_mapsDailyCountRowsWithCompanyFilter() throws Exception {
        LocalDate from = LocalDate.of(2026, 11, 22);
        LocalDate to = LocalDate.of(2026, 12, 21);
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("FROM job_svc.jobs")
                        && sql.contains("company_id = ?")
                        && sql.contains("AT TIME ZONE 'Asia/Shanghai'")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.DailyCount>>any(), eq(5L), eq(from), eq(to)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    when(rs.getString("d")).thenReturn("2026-12-20");
                    when(rs.getLong("cnt")).thenReturn(4L);
                    return List.of(mapper.mapRow(rs, 0));
                });

        List<AnalyticsRepository.DailyCount> trend = repository.hrJobTrend(5L, from, to);

        assertThat(trend).containsExactly(new AnalyticsRepository.DailyCount("2026-12-20", 4));
    }

    @Test
    void hrAvgOfferResponseDays_mapsNumericAverageAndHandlesNull() {
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql.contains("FROM application_svc.offers")
                        && sql.contains("responded_at IS NOT NULL")
                        && sql.contains("company_id = ?")),
                eq(java.math.BigDecimal.class), eq(5L)))
                .thenReturn(new java.math.BigDecimal("2.456"))
                .thenReturn(null);

        assertThat(repository.hrAvgOfferResponseDays(5L)).isEqualTo(2.456);
        assertThat(repository.hrAvgOfferResponseDays(5L)).isNull();
    }

    @Test
    void trendQueries_mapDailyCountRowsWithAsiaShanghaiDateRange() throws Exception {
        LocalDate from = LocalDate.of(2026, 12, 15);
        LocalDate to = LocalDate.of(2026, 12, 21);
        when(jdbcTemplate.query(argThat(sql -> sql.contains("FROM application_svc.applications")
                        && sql.contains("company_id = ?")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.DailyCount>>any(), eq(5L), eq(from), eq(to)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    when(rs.getString("d")).thenReturn("2026-12-19");
                    when(rs.getLong("cnt")).thenReturn(2L);
                    return List.of(mapper.mapRow(rs, 0));
                });
        when(jdbcTemplate.query(argThat(sql -> sql.contains("FROM application_svc.applications")
                        && !sql.contains("company_id")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.DailyCount>>any(), eq(from), eq(to)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    return List.of(mapper.mapRow(rs, 0));
                });
        when(jdbcTemplate.query(contains("FROM job_svc.jobs"),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.DailyCount>>any(), eq(from), eq(to)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    return List.of(mapper.mapRow(rs, 0));
                });

        List<AnalyticsRepository.DailyCount> hrTrend = repository.hrApplicationTrend(5L, from, to);
        List<AnalyticsRepository.DailyCount> appTrend = repository.applicationTrend(from, to);
        List<AnalyticsRepository.DailyCount> jobTrend = repository.jobTrend(from, to);

        assertThat(hrTrend).containsExactly(new AnalyticsRepository.DailyCount("2026-12-19", 2));
        assertThat(appTrend).containsExactly(new AnalyticsRepository.DailyCount("2026-12-19", 2));
        assertThat(jobTrend).containsExactly(new AnalyticsRepository.DailyCount("2026-12-19", 2));
        verify(jdbcTemplate).query(contains("AT TIME ZONE 'Asia/Shanghai'"),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.DailyCount>>any(), eq(5L), eq(from), eq(to));
        verify(jdbcTemplate).query(contains("FROM job_svc.jobs"),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.DailyCount>>any(), eq(from), eq(to));
    }

    @Test
    void adminGroupQueries_mapKeyCountRowsAndMergeDuplicates() throws Exception {
        when(jdbcTemplate.query(contains("FROM user_svc.users"),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.KeyCount>>any()))
                .thenAnswer(inv -> List.of(readKeyCountRow(inv.getArgument(1)),
                        readKeyCountRow(inv.getArgument(1), "SEEKER", 3L),
                        readKeyCountRow(inv.getArgument(1), null, 9L)));

        Map<String, Long> counts = repository.userRoleCounts();

        // 第一行（HR/10）与第三行 key=null 被忽略/合并：HR 10 + null 忽略 + SEEKER 3
        assertThat(counts).containsExactly(Map.entry("HR", 10L), Map.entry("SEEKER", 3L));
    }

    @Test
    void adminAggregates_mapInterviewTotalsAndOfferTotalsWithoutCompanyFilter() throws Exception {
        when(jdbcTemplate.queryForObject(
                ArgumentMatchers.<String>argThat(sql -> sql.contains("interview_invites") && !sql.contains("company_id")),
                any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    when(rs.getLong("total")).thenReturn(6L);
                    when(rs.getLong("completed")).thenReturn(4L);
                    return mapper.mapRow(rs, 0);
                });
        when(jdbcTemplate.queryForObject(contains("FROM application_svc.offers"), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    when(rs.getLong("total")).thenReturn(5L);
                    when(rs.getLong("accepted")).thenReturn(2L);
                    when(rs.getLong("declined")).thenReturn(1L);
                    when(rs.getLong("expired")).thenReturn(1L);
                    when(rs.getLong("sent")).thenReturn(1L);
                    return mapper.mapRow(rs, 0);
                });

        AnalyticsRepository.InterviewTotals interviews = repository.interviewTotals();
        AnalyticsRepository.OfferStats offers = repository.offerTotals();

        assertThat(interviews).isEqualTo(new AnalyticsRepository.InterviewTotals(6, 4));
        assertThat(offers).isEqualTo(new AnalyticsRepository.OfferStats(5, 2, 1, 1, 1));
    }

    // ------------------------------------------------------------------ 操作日志聚合（M4 §3.2 / M8 §4.1）

    @Test
    void auditLogTypes_fixedOrderIncludesNewSources() {
        assertThat(AnalyticsRepository.AUDIT_LOG_TYPES).containsExactly(
                "COMPANY_AUDIT", "JOB_REVIEW", "REPORT_HANDLE", "USER_STATUS", "USER_WARN", "ADMIN_OP",
                "TALENT_AUDIT");
        assertThat(AnalyticsRepository.LOG_TYPE_USER_WARN).isEqualTo("USER_WARN");
        assertThat(AnalyticsRepository.LOG_TYPE_ADMIN_OP).isEqualTo("ADMIN_OP");
        assertThat(AnalyticsRepository.LOG_TYPE_TALENT_AUDIT).isEqualTo("TALENT_AUDIT");
    }

    @Test
    void auditLogCount_withoutType_unionsAllSevenSources() {
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql.startsWith("SELECT count(*) FROM (")
                        && sql.contains("UNION ALL")
                        && sql.contains("FROM company_svc.company_audits")
                        && sql.contains("FROM job_svc.job_reviews")
                        && sql.contains("WHERE decision IS NOT NULL")
                        && sql.contains("FROM job_svc.reports")
                        && sql.contains("WHERE handled_at IS NOT NULL")
                        && sql.contains("FROM user_svc.admin_operations")
                        && sql.contains("WHERE action IN ('USER_ENABLED', 'USER_DISABLED')")
                        && sql.contains("WHERE action = 'USER_WARNED'")
                        && sql.contains("FROM user_svc.admin_audit_events")
                        && sql.contains("COALESCE(target_id, 0) AS target_id")
                        && sql.contains("'ADMIN_OP' AS log_type")
                        && sql.contains("FROM talent_svc.talent_audit_events")
                        && sql.contains("'TALENT_AUDIT' AS log_type")
                        && countUnionBranches(sql) == 7),
                eq(Long.class)))
                .thenReturn(42L);

        long count = repository.auditLogCount(null);

        assertThat(count).isEqualTo(42L);
    }

    @Test
    void auditUnion_allBranchesProjectSameTwelveColumnsWithExplicitTargetTypes() {
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql.startsWith("SELECT count(*) FROM (") && countUnionBranches(sql) == 7),
                eq(Long.class)))
                .thenReturn(0L);

        repository.auditLogCount(null);

        org.mockito.ArgumentCaptor<String> captor = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(jdbcTemplate).queryForObject(captor.capture(), eq(Long.class));
        String unionSql = captor.getValue();
        int start = unionSql.indexOf('(') + 1;
        int end = unionSql.lastIndexOf(')');
        String inner = unionSql.substring(start, end);
        String[] branches = inner.split("\nUNION ALL\n");
        assertThat(branches).hasSize(7);
        for (String branch : branches) {
            int selectIdx = branch.indexOf("SELECT ") + "SELECT ".length();
            int fromIdx = branch.indexOf("\nFROM ");
            assertThat(fromIdx).as("branch has top-level FROM: %s", branch).isPositive();
            String selectList = branch.substring(selectIdx, fromIdx);
            assertThat(topLevelColumnCount(selectList)).as("12 columns in branch: %s", branch).isEqualTo(12);
            assertThat(selectList.trim()).endsWith("AS target_type");
        }
        assertThat(inner).contains(
                "CAST(id AS BIGINT) AS row_id",
                "CAST(actor_user_id AS BIGINT) AS actor_id",
                "CAST(summary AS VARCHAR) AS reason",
                "CAST(target_type AS VARCHAR) AS target_type",
                "CAST(created_at AS TIMESTAMPTZ) AS created_at");
    }

    private static int countUnionBranches(String sql) {
        int count = 0;
        int idx = 0;
        while ((idx = sql.indexOf("UNION ALL", idx)) >= 0) {
            count++;
            idx += "UNION ALL".length();
        }
        return count + 1;
    }

    private static int topLevelColumnCount(String selectList) {
        int depth = 0;
        int cols = 1;
        boolean inQuote = false;
        for (char c : selectList.toCharArray()) {
            if (c == '\'') {
                inQuote = !inQuote;
            } else if (!inQuote) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                } else if (c == ',' && depth == 0) {
                    cols++;
                }
            }
        }
        return cols;
    }

    @Test
    void auditLogCount_talentAuditType_selectsOnlyTalentAuditEvents() {
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql.contains("FROM talent_svc.talent_audit_events")
                        && sql.contains("'TALENT_AUDIT' AS log_type")
                        && !sql.contains("company_svc.company_audits")
                        && !sql.contains("job_svc.job_reviews")
                        && !sql.contains("job_svc.reports")
                        && !sql.contains("user_svc.admin_operations")
                        && !sql.contains("user_svc.admin_audit_events")
                        && !sql.contains("UNION ALL")),
                eq(Long.class)))
                .thenReturn(7L);

        assertThat(repository.auditLogCount("TALENT_AUDIT")).isEqualTo(7L);
    }

    @Test
    void auditLogPage_talentAuditType_singleSourceWithCastsAndMapsTargetType() throws Exception {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("'TALENT_AUDIT' AS log_type")
                        && sql.contains("FROM talent_svc.talent_audit_events")
                        && sql.contains("CAST(id AS BIGINT) AS row_id")
                        && sql.contains("CAST(actor_user_id AS BIGINT) AS actor_id")
                        && sql.contains("AS target_id")
                        && sql.contains("CAST(action AS VARCHAR) AS action")
                        && sql.contains("CAST(summary AS VARCHAR) AS reason")
                        && sql.contains("CAST(created_at AS TIMESTAMPTZ) AS created_at")
                        && sql.contains("CAST(target_type AS VARCHAR) AS target_type")
                        && !sql.contains("UNION ALL")
                        && sql.endsWith("ORDER BY created_at DESC, log_type ASC, row_id DESC LIMIT ? OFFSET ?")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any(), eq(10), eq(0L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    when(rs.getString("log_type")).thenReturn("TALENT_AUDIT");
                    when(rs.getLong("row_id")).thenReturn(31L);
                    when(rs.getObject("actor_id", Long.class)).thenReturn(null);
                    when(rs.getLong("target_id")).thenReturn(42L);
                    when(rs.getString("action")).thenReturn("INV_APPROVED");
                    when(rs.getString("reason")).thenReturn("批次状态 PENDING_APPROVAL → APPROVED");
                    when(rs.getString("risk_level")).thenReturn(null);
                    when(rs.getString("note")).thenReturn(null);
                    when(rs.getString("job_title")).thenReturn(null);
                    when(rs.getString("target_type")).thenReturn("INVENTORY_BATCH");
                    when(rs.getObject("created_at", OffsetDateTime.class))
                            .thenReturn(OffsetDateTime.parse("2026-12-21T02:00:00Z"));
                    return List.of(mapper.mapRow(rs, 0));
                });

        List<AnalyticsRepository.AuditLogRow> rows = repository.auditLogPage("TALENT_AUDIT", 10, 0L);

        assertThat(rows).containsExactly(new AnalyticsRepository.AuditLogRow(
                "TALENT_AUDIT", 31L, null, 42L, "INV_APPROVED", "批次状态 PENDING_APPROVAL → APPROVED",
                null, null, null, null, Instant.parse("2026-12-21T02:00:00Z"), "INVENTORY_BATCH"));
    }

    @Test
    void auditLogRowsBySource_talentAuditQueriesTalentTableWithSourceLimit() {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("'TALENT_AUDIT' AS log_type")
                        && sql.contains("FROM talent_svc.talent_audit_events")
                        && sql.contains("CAST(target_type AS VARCHAR) AS target_type")
                        && !sql.contains("UNION ALL")
                        && sql.endsWith("ORDER BY created_at DESC, row_id DESC LIMIT 5000")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any()))
                .thenReturn(List.of());

        assertThat(repository.auditLogRowsBySource("TALENT_AUDIT")).isEmpty();
    }

    @Test
    void auditLogCount_withType_selectsOnlyThatSourceAndHandlesNull() {
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql.contains("FROM job_svc.reports")
                        && !sql.contains("company_svc.company_audits")
                        && !sql.contains("job_svc.job_reviews")
                        && !sql.contains("user_svc.admin_operations")
                        && !sql.contains("user_svc.admin_audit_events")
                        && !sql.contains("UNION ALL")),
                eq(Long.class)))
                .thenReturn(null);

        assertThat(repository.auditLogCount("REPORT_HANDLE")).isZero();
    }

    @Test
    void auditLogRowsBySource_userStatusFiltersToEnabledAndDisabledOnly() {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("'USER_STATUS' AS log_type")
                        && sql.contains("FROM user_svc.admin_operations")
                        && sql.contains("WHERE action IN ('USER_ENABLED', 'USER_DISABLED')")
                        && !sql.contains("USER_WARNED")
                        && !sql.contains("UNION ALL")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any()))
                .thenReturn(List.of());

        assertThat(repository.auditLogRowsBySource("USER_STATUS")).isEmpty();
    }

    @Test
    void auditLogRowsBySource_userWarnSelectsOnlyWarnedOperations() {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("'USER_WARN' AS log_type")
                        && sql.contains("FROM user_svc.admin_operations")
                        && sql.contains("WHERE action = 'USER_WARNED'")
                        && sql.contains("detail AS reason")
                        && sql.contains("target_user_id AS target_id")
                        && !sql.contains("UNION ALL")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any()))
                .thenReturn(List.of());

        assertThat(repository.auditLogRowsBySource("USER_WARN")).isEmpty();
    }

    @Test
    void auditLogRowsBySource_adminOpSelectsAdminAuditEventsWithCoalescedTarget() {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("'ADMIN_OP' AS log_type")
                        && sql.contains("FROM user_svc.admin_audit_events")
                        && sql.contains("admin_id AS actor_id")
                        && sql.contains("COALESCE(target_id, 0) AS target_id")
                        && sql.contains("detail AS reason")
                        && sql.contains("created_at AS created_at")
                        && !sql.contains("UNION ALL")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any()))
                .thenReturn(List.of());

        assertThat(repository.auditLogRowsBySource("ADMIN_OP")).isEmpty();
    }

    @Test
    void auditLogPage_mapsUnionRowsWithOrderAndLimitOffset() throws Exception {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("FROM company_svc.company_audits")
                        && sql.contains("UNION ALL")
                        && sql.contains("ORDER BY created_at DESC, log_type ASC, row_id DESC")
                        && sql.endsWith("LIMIT ? OFFSET ?")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any(), eq(5), eq(10L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    when(rs.getString("log_type")).thenReturn("REPORT_HANDLE");
                    when(rs.getLong("row_id")).thenReturn(5L);
                    when(rs.getObject("actor_id", Long.class)).thenReturn(1L);
                    when(rs.getLong("target_id")).thenReturn(5L);
                    when(rs.getString("action")).thenReturn("RESOLVED");
                    when(rs.getString("reason")).thenReturn("虚假信息");
                    when(rs.getString("risk_level")).thenReturn(null);
                    when(rs.getString("note")).thenReturn("违规属实");
                    when(rs.getObject("job_id", Long.class)).thenReturn(11L);
                    when(rs.getString("job_title")).thenReturn("Java工程师");
                    when(rs.getObject("created_at", OffsetDateTime.class))
                            .thenReturn(OffsetDateTime.parse("2026-12-20T17:16:18.716472Z"));
                    return List.of(mapper.mapRow(rs, 0));
                });

        List<AnalyticsRepository.AuditLogRow> rows = repository.auditLogPage(null, 5, 10L);

        assertThat(rows).containsExactly(new AnalyticsRepository.AuditLogRow(
                "REPORT_HANDLE", 5L, 1L, 5L, "RESOLVED", "虚假信息", null, "违规属实", 11L, "Java工程师",
                Instant.parse("2026-12-20T17:16:18.716472Z")));
    }

    @Test
    void auditLogPage_withType_usesSingleSourceWithoutUnion() {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("FROM user_svc.admin_operations")
                        && sql.endsWith("ORDER BY created_at DESC, log_type ASC, row_id DESC LIMIT ? OFFSET ?")
                        && !sql.contains("UNION ALL")
                        && !sql.contains("company_svc.company_audits")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any(), eq(10), eq(0L)))
                .thenReturn(List.of());

        assertThat(repository.auditLogPage("USER_STATUS", 10, 0L)).isEmpty();
    }

    @Test
    void auditLogRowsBySource_returnsOrderedRowsAndRejectsUnknownType() {
        when(jdbcTemplate.query(
                argThat((String sql) -> sql.contains("FROM job_svc.job_reviews")
                        && sql.contains("WHERE decision IS NOT NULL")
                        && sql.endsWith("ORDER BY created_at DESC, row_id DESC LIMIT 5000")),
                ArgumentMatchers.<RowMapper<AnalyticsRepository.AuditLogRow>>any()))
                .thenReturn(null);

        assertThat(repository.auditLogRowsBySource("JOB_REVIEW")).isEmpty();
        assertThatThrownBy(() -> repository.auditLogRowsBySource("UNKNOWN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @SuppressWarnings("unchecked")
    private Object readKeyCountRow(RowMapper<?> rawMapper) throws Exception {
        return readKeyCountRow(rawMapper, "HR", 10L);
    }

    @SuppressWarnings("unchecked")
    private Object readKeyCountRow(RowMapper<?> rawMapper, String key, long count) throws Exception {
        when(rs.getString(1)).thenReturn(key);
        when(rs.getLong(2)).thenReturn(count);
        return ((RowMapper<Object>) rawMapper).mapRow(rs, 0);
    }
}
