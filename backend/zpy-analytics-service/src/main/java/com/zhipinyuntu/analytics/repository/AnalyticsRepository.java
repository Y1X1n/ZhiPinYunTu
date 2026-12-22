package com.zhipinyuntu.analytics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 数据服务只读统计查询（M3_CONTRACTS §2 / M4_CONTRACTS §3.2）。
 *
 * <p>只读跨 schema 查询：{@code user_svc.users}、{@code company_svc.companies}、{@code job_svc.jobs}、
 * {@code application_svc.applications}、{@code application_svc.interview_invites}、
 * {@code application_svc.offers}、{@code hub_svc.hub_tasks}；管理端操作日志聚合读取
 * {@code company_svc.company_audits} / {@code job_svc.job_reviews} / {@code job_svc.reports} /
 * {@code user_svc.admin_operations}（USER_STATUS + USER_WARN）/ {@code user_svc.admin_audit_events} /
 * {@code talent_svc.talent_audit_events}（TALENT_AUDIT）；本服务不写任何业务表。</p>
 *
 * <p>日期分组统一按 {@code AT TIME ZONE 'Asia/Shanghai'} 转本地日期，趋势返回 {@code YYYY-MM-DD}；
 * 起止日期由调用方按 Asia/Shanghai 计算传入（不依赖数据库会话时区）。</p>
 *
 * <p>本类只负责查询与行映射；单表查询异常由 {@code AnalyticsService} / {@code AuditLogService}
 * 捕获降级（返回 0/空并记日志）。</p>
 *
 * @author zhipinyuntu
 */
@Repository
public class AnalyticsRepository {

    // ------------------------------------------------------------------
    // SQL（HR：按 company_id 过滤）
    // ------------------------------------------------------------------

    private static final String HR_JOBS_SQL = """
            SELECT count(*) AS total,
                   count(*) FILTER (WHERE status = 'PUBLISHED') AS published,
                   count(*) FILTER (WHERE status = 'REVIEWING') AS reviewing,
                   count(*) FILTER (WHERE status = 'PAUSED') AS paused,
                   count(*) FILTER (WHERE status = 'OFFLINE') AS offline
            FROM job_svc.jobs
            WHERE company_id = ?
            """;

    private static final String HR_APPLICATION_SUMMARY_SQL = """
            SELECT count(*) AS total,
                   count(*) FILTER (WHERE match_status = 'DONE') AS match_done,
                   avg(match_score) FILTER (WHERE match_status = 'DONE') AS avg_match_score
            FROM application_svc.applications
            WHERE company_id = ?
            """;

    private static final String HR_APPLICATION_STATUS_SQL = """
            SELECT status, count(*) AS cnt
            FROM application_svc.applications
            WHERE company_id = ?
            GROUP BY status
            """;

    private static final String HR_INTERVIEWS_SQL = """
            SELECT count(*) AS total,
                   count(*) FILTER (WHERE status = 'COMPLETED') AS completed,
                   count(*) FILTER (WHERE report_ready) AS report_ready
            FROM application_svc.interview_invites
            WHERE company_id = ?
            """;

    private static final String HR_OFFERS_SQL = """
            SELECT count(*) AS total,
                   count(*) FILTER (WHERE status = 'ACCEPTED') AS accepted,
                   count(*) FILTER (WHERE status = 'DECLINED') AS declined,
                   count(*) FILTER (WHERE status = 'EXPIRED') AS expired,
                   count(*) FILTER (WHERE status = 'SENT') AS sent
            FROM application_svc.offers
            WHERE company_id = ?
            """;

    private static final String HR_INVITED_APPLICATIONS_SQL = """
            SELECT count(DISTINCT application_id)
            FROM application_svc.interview_invites
            WHERE company_id = ?
            """;

    private static final String HR_APPLICATION_TREND_SQL = """
            SELECT to_char((created_at AT TIME ZONE 'Asia/Shanghai')::date, 'YYYY-MM-DD') AS d,
                   count(*) AS cnt
            FROM application_svc.applications
            WHERE company_id = ?
              AND (created_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?
            GROUP BY 1
            """;

    private static final String HR_JOB_TREND_SQL = """
            SELECT to_char((created_at AT TIME ZONE 'Asia/Shanghai')::date, 'YYYY-MM-DD') AS d,
                   count(*) AS cnt
            FROM job_svc.jobs
            WHERE company_id = ?
              AND (created_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?
            GROUP BY 1
            """;

    /** Offer 平均响应天数（created_at → responded_at，仅已响应 Offer；无数据返回 null）。 */
    private static final String HR_AVG_OFFER_RESPONSE_DAYS_SQL = """
            SELECT avg(EXTRACT(EPOCH FROM (responded_at - created_at)) / 86400.0) AS avg_days
            FROM application_svc.offers
            WHERE company_id = ?
              AND responded_at IS NOT NULL
            """;

    // ------------------------------------------------------------------
    // SQL（ADMIN：全平台）
    // ------------------------------------------------------------------

    private static final String USER_ROLE_SQL = """
            SELECT role, count(*) AS cnt
            FROM user_svc.users
            GROUP BY role
            """;

    private static final String COMPANY_CERT_STATUS_SQL = """
            SELECT cert_status, count(*) AS cnt
            FROM company_svc.companies
            GROUP BY cert_status
            """;

    private static final String JOB_STATUS_SQL = """
            SELECT status, count(*) AS cnt
            FROM job_svc.jobs
            GROUP BY status
            """;

    private static final String APPLICATION_STATUS_SQL = """
            SELECT status, count(*) AS cnt
            FROM application_svc.applications
            GROUP BY status
            """;

    private static final String ADMIN_INTERVIEWS_SQL = """
            SELECT count(*) AS total,
                   count(*) FILTER (WHERE status = 'COMPLETED') AS completed
            FROM application_svc.interview_invites
            """;

    private static final String ADMIN_OFFERS_SQL = """
            SELECT count(*) AS total,
                   count(*) FILTER (WHERE status = 'ACCEPTED') AS accepted,
                   count(*) FILTER (WHERE status = 'DECLINED') AS declined,
                   count(*) FILTER (WHERE status = 'EXPIRED') AS expired,
                   count(*) FILTER (WHERE status = 'SENT') AS sent
            FROM application_svc.offers
            """;

    private static final String HUB_STATUS_SQL = """
            SELECT status, count(*) AS cnt
            FROM hub_svc.hub_tasks
            GROUP BY status
            """;

    private static final String APPLICATION_TREND_SQL = """
            SELECT to_char((created_at AT TIME ZONE 'Asia/Shanghai')::date, 'YYYY-MM-DD') AS d,
                   count(*) AS cnt
            FROM application_svc.applications
            WHERE (created_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?
            GROUP BY 1
            """;

    private static final String JOB_TREND_SQL = """
            SELECT to_char((created_at AT TIME ZONE 'Asia/Shanghai')::date, 'YYYY-MM-DD') AS d,
                   count(*) AS cnt
            FROM job_svc.jobs
            WHERE (created_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?
            GROUP BY 1
            """;

    // ------------------------------------------------------------------
    // 管理端操作日志聚合（ADM-SYS-03，M4_CONTRACTS §3.2；只读跨表 UNION ALL）
    // ------------------------------------------------------------------

    /** 日志来源类型：企业认证审核（company_svc.company_audits）。 */
    public static final String LOG_TYPE_COMPANY_AUDIT = "COMPANY_AUDIT";
    /** 日志来源类型：职位内容审核（job_svc.job_reviews where decision is not null）。 */
    public static final String LOG_TYPE_JOB_REVIEW = "JOB_REVIEW";
    /** 日志来源类型：职位举报处置（job_svc.reports where handled_at is not null）。 */
    public static final String LOG_TYPE_REPORT_HANDLE = "REPORT_HANDLE";
    /** 日志来源类型：用户状态变更（user_svc.admin_operations，仅 USER_ENABLED / USER_DISABLED）。 */
    public static final String LOG_TYPE_USER_STATUS = "USER_STATUS";
    /** 日志来源类型：用户警告（user_svc.admin_operations where action='USER_WARNED'，M8 §4.1）。 */
    public static final String LOG_TYPE_USER_WARN = "USER_WARN";
    /** 日志来源类型：管理端审计事件（user_svc.admin_audit_events，M8 §4.1）。 */
    public static final String LOG_TYPE_ADMIN_OP = "ADMIN_OP";
    /** 日志来源类型：人才管理审计事件（talent_svc.talent_audit_events，GJ-SEC）。 */
    public static final String LOG_TYPE_TALENT_AUDIT = "TALENT_AUDIT";

    /** 全部日志来源（固定顺序；type 为空时按此顺序 UNION ALL）。 */
    public static final List<String> AUDIT_LOG_TYPES = List.of(
            LOG_TYPE_COMPANY_AUDIT, LOG_TYPE_JOB_REVIEW, LOG_TYPE_REPORT_HANDLE, LOG_TYPE_USER_STATUS,
            LOG_TYPE_USER_WARN, LOG_TYPE_ADMIN_OP, LOG_TYPE_TALENT_AUDIT);

    /** 单来源兜底查询上限（降级路径防全表加载；与导出上限一致）。 */
    public static final int AUDIT_LOG_SOURCE_LIMIT = 5000;

    /**
     * 统一列（12 列）：log_type, row_id, actor_id, target_id, action, reason, risk_level, note,
     * job_id, job_title, created_at, target_type。
     * 说明：USER_STATUS 来源的 {@code reason} 列承载 admin_operations.detail；
     * TALENT_AUDIT 来源的 {@code reason} 列承载 talent_audit_events.summary，{@code target_type} 列承载业务对象类型
     * （其余 6 源 {@code target_type} 恒为 NULL，保持 UNION ALL 列数与类型完全一致）。
     */
    private static final String AUDIT_SOURCE_COMPANY_AUDIT = """
            SELECT 'COMPANY_AUDIT' AS log_type, id AS row_id, auditor_id AS actor_id, company_id AS target_id,
                   action AS action, reason AS reason, CAST(NULL AS varchar) AS risk_level,
                   CAST(NULL AS text) AS note, CAST(NULL AS bigint) AS job_id,
                   CAST(NULL AS varchar) AS job_title, created_at AS created_at,
                   CAST(NULL AS varchar) AS target_type
            FROM company_svc.company_audits
            """;

    private static final String AUDIT_SOURCE_JOB_REVIEW = """
            SELECT 'JOB_REVIEW' AS log_type, id AS row_id, reviewer_id AS actor_id, job_id AS target_id,
                   decision AS action, reason AS reason, risk_level AS risk_level,
                   CAST(NULL AS text) AS note, CAST(NULL AS bigint) AS job_id,
                   CAST(NULL AS varchar) AS job_title, created_at AS created_at,
                   CAST(NULL AS varchar) AS target_type
            FROM job_svc.job_reviews
            WHERE decision IS NOT NULL
            """;

    private static final String AUDIT_SOURCE_REPORT_HANDLE = """
            SELECT 'REPORT_HANDLE' AS log_type, id AS row_id, handled_by AS actor_id, id AS target_id,
                   status AS action, reason AS reason, CAST(NULL AS varchar) AS risk_level,
                   handle_note AS note, job_id AS job_id, job_title AS job_title, handled_at AS created_at,
                   CAST(NULL AS varchar) AS target_type
            FROM job_svc.reports
            WHERE handled_at IS NOT NULL
            """;

    private static final String AUDIT_SOURCE_USER_STATUS = """
            SELECT 'USER_STATUS' AS log_type, id AS row_id, admin_id AS actor_id, target_user_id AS target_id,
                   action AS action, detail AS reason, CAST(NULL AS varchar) AS risk_level,
                   CAST(NULL AS text) AS note, CAST(NULL AS bigint) AS job_id,
                   CAST(NULL AS varchar) AS job_title, created_at AS created_at,
                   CAST(NULL AS varchar) AS target_type
            FROM user_svc.admin_operations
            WHERE action IN ('USER_ENABLED', 'USER_DISABLED')
            """;

    private static final String AUDIT_SOURCE_USER_WARN = """
            SELECT 'USER_WARN' AS log_type, id AS row_id, admin_id AS actor_id, target_user_id AS target_id,
                   action AS action, detail AS reason, CAST(NULL AS varchar) AS risk_level,
                   CAST(NULL AS text) AS note, CAST(NULL AS bigint) AS job_id,
                   CAST(NULL AS varchar) AS job_title, created_at AS created_at,
                   CAST(NULL AS varchar) AS target_type
            FROM user_svc.admin_operations
            WHERE action = 'USER_WARNED'
            """;

    private static final String AUDIT_SOURCE_ADMIN_OP = """
            SELECT 'ADMIN_OP' AS log_type, id AS row_id, admin_id AS actor_id, COALESCE(target_id, 0) AS target_id,
                   action AS action, detail AS reason, CAST(NULL AS varchar) AS risk_level,
                   CAST(NULL AS text) AS note, CAST(NULL AS bigint) AS job_id,
                   CAST(NULL AS varchar) AS job_title, created_at AS created_at,
                   CAST(NULL AS varchar) AS target_type
            FROM user_svc.admin_audit_events
            """;

    /**
     * TALENT_AUDIT 来源：target_id 为 varchar，安全转 bigint（非 1–18 位纯数字回退 0，避免非数字/溢出导致整条 UNION 失败）；
     * 显式 CAST 对齐其余来源的 BIGINT / VARCHAR / TIMESTAMPTZ 类型。
     */
    private static final String AUDIT_SOURCE_TALENT_AUDIT = """
            SELECT 'TALENT_AUDIT' AS log_type, CAST(id AS BIGINT) AS row_id,
                   CAST(actor_user_id AS BIGINT) AS actor_id,
                   CAST(CASE WHEN target_id ~ '^[0-9]{1,18}$' THEN target_id ELSE '0' END AS BIGINT) AS target_id,
                   CAST(action AS VARCHAR) AS action, CAST(summary AS VARCHAR) AS reason,
                   CAST(NULL AS varchar) AS risk_level,
                   CAST(NULL AS text) AS note, CAST(NULL AS bigint) AS job_id,
                   CAST(NULL AS varchar) AS job_title, CAST(created_at AS TIMESTAMPTZ) AS created_at,
                   CAST(target_type AS VARCHAR) AS target_type
            FROM talent_svc.talent_audit_events
            """;

    private static final RowMapper<AuditLogRow> AUDIT_ROW_MAPPER = (rs, rowNum) -> {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new AuditLogRow(
                rs.getString("log_type"),
                rs.getLong("row_id"),
                rs.getObject("actor_id", Long.class),
                rs.getLong("target_id"),
                rs.getString("action"),
                rs.getString("reason"),
                rs.getString("risk_level"),
                rs.getString("note"),
                rs.getObject("job_id", Long.class),
                rs.getString("job_title"),
                createdAt == null ? null : createdAt.toInstant(),
                rs.getString("target_type"));
    };

    private final JdbcTemplate jdbcTemplate;

    public AnalyticsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // ------------------------------------------------------------------
    // HR 查询
    // ------------------------------------------------------------------

    /**
     * 本企业职位统计（job_svc.jobs 按 status 计数）。
     */
    public JobStats hrJobs(long companyId) {
        JobStats stats = jdbcTemplate.queryForObject(HR_JOBS_SQL, (rs, rowNum) -> new JobStats(
                rs.getLong("total"),
                rs.getLong("published"),
                rs.getLong("reviewing"),
                rs.getLong("paused"),
                rs.getLong("offline")), companyId);
        return stats == null ? JobStats.EMPTY : stats;
    }

    /**
     * 本企业投递统计：总数 / match_status=DONE 数 / DONE 平均分 / 各状态计数。
     */
    public ApplicationAggregate hrApplications(long companyId) {
        ApplicationSummary summary = jdbcTemplate.queryForObject(HR_APPLICATION_SUMMARY_SQL, (rs, rowNum) ->
                new ApplicationSummary(
                        rs.getLong("total"),
                        rs.getLong("match_done"),
                        toDouble(rs.getBigDecimal("avg_match_score"))), companyId);
        Map<String, Long> statusCounts = queryKeyCounts(HR_APPLICATION_STATUS_SQL, companyId);
        if (summary == null) {
            return new ApplicationAggregate(0, 0, null, statusCounts);
        }
        return new ApplicationAggregate(summary.total(), summary.matchDone(), summary.avgMatchScore(), statusCounts);
    }

    /** PG numeric（avg 聚合）经 BigDecimal 安全转 Double（getObject(col, Double.class) 不受支持）。 */
    private static Double toDouble(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    /**
     * 本企业面试邀约统计（interview_invites 按 company_id）。
     */
    public InterviewStats hrInterviews(long companyId) {
        InterviewStats stats = jdbcTemplate.queryForObject(HR_INTERVIEWS_SQL, (rs, rowNum) -> new InterviewStats(
                rs.getLong("total"),
                rs.getLong("completed"),
                rs.getLong("report_ready")), companyId);
        return stats == null ? InterviewStats.EMPTY : stats;
    }

    /**
     * 本企业 Offer 统计（offers 按 company_id）。
     */
    public OfferStats hrOffers(long companyId) {
        OfferStats stats = jdbcTemplate.queryForObject(HR_OFFERS_SQL, (rs, rowNum) -> new OfferStats(
                rs.getLong("total"),
                rs.getLong("accepted"),
                rs.getLong("declined"),
                rs.getLong("expired"),
                rs.getLong("sent")), companyId);
        return stats == null ? OfferStats.EMPTY : stats;
    }

    /**
     * 本企业「有邀约的投递数」（interview_invites 按 company_id 去重 application_id）。
     */
    public long hrInvitedApplications(long companyId) {
        Long count = jdbcTemplate.queryForObject(HR_INVITED_APPLICATIONS_SQL, Long.class, companyId);
        return count == null ? 0L : count;
    }

    /**
     * 本企业近 N 天投递趋势（按 Asia/Shanghai 本地日期分组，仅返回有数据的日期）。
     */
    public List<DailyCount> hrApplicationTrend(long companyId, LocalDate from, LocalDate to) {
        return jdbcTemplate.query(HR_APPLICATION_TREND_SQL, (rs, rowNum) ->
                new DailyCount(rs.getString("d"), rs.getLong("cnt")), companyId, from, to);
    }

    /**
     * 本企业近 N 天新增职位趋势（job_svc.jobs 按 created_at 的 Asia/Shanghai 本地日期分组，仅返回有数据的日期）。
     */
    public List<DailyCount> hrJobTrend(long companyId, LocalDate from, LocalDate to) {
        return jdbcTemplate.query(HR_JOB_TREND_SQL, (rs, rowNum) ->
                new DailyCount(rs.getString("d"), rs.getLong("cnt")), companyId, from, to);
    }

    /**
     * 本企业 Offer 平均响应天数：已响应 Offer（responded_at IS NOT NULL）的 responded_at - created_at 平均值；
     * 无已响应 Offer 时返回 {@code null}。
     */
    public Double hrAvgOfferResponseDays(long companyId) {
        BigDecimal avg = jdbcTemplate.queryForObject(HR_AVG_OFFER_RESPONSE_DAYS_SQL, BigDecimal.class, companyId);
        return toDouble(avg);
    }

    // ------------------------------------------------------------------
    // ADMIN 查询
    // ------------------------------------------------------------------

    /**
     * 全平台用户按 role 计数（user_svc.users）。
     */
    public Map<String, Long> userRoleCounts() {
        return queryKeyCounts(USER_ROLE_SQL);
    }

    /**
     * 全平台企业按 cert_status 计数（company_svc.companies）。
     */
    public Map<String, Long> companyCertStatusCounts() {
        return queryKeyCounts(COMPANY_CERT_STATUS_SQL);
    }

    /**
     * 全平台职位按 status 计数（job_svc.jobs）。
     */
    public Map<String, Long> jobStatusCounts() {
        return queryKeyCounts(JOB_STATUS_SQL);
    }

    /**
     * 全平台投递按 status 计数（application_svc.applications）。
     */
    public Map<String, Long> applicationStatusCounts() {
        return queryKeyCounts(APPLICATION_STATUS_SQL);
    }

    /**
     * 全平台面试邀约总数 / 已完成数（application_svc.interview_invites）。
     */
    public InterviewTotals interviewTotals() {
        InterviewTotals totals = jdbcTemplate.queryForObject(ADMIN_INTERVIEWS_SQL, (rs, rowNum) ->
                new InterviewTotals(rs.getLong("total"), rs.getLong("completed")));
        return totals == null ? InterviewTotals.EMPTY : totals;
    }

    /**
     * 全平台 Offer 统计（application_svc.offers）。
     */
    public OfferStats offerTotals() {
        OfferStats stats = jdbcTemplate.queryForObject(ADMIN_OFFERS_SQL, (rs, rowNum) -> new OfferStats(
                rs.getLong("total"),
                rs.getLong("accepted"),
                rs.getLong("declined"),
                rs.getLong("expired"),
                rs.getLong("sent")));
        return stats == null ? OfferStats.EMPTY : stats;
    }

    /**
     * 全平台中枢任务按 status 计数（hub_svc.hub_tasks）。
     */
    public Map<String, Long> hubStatusCounts() {
        return queryKeyCounts(HUB_STATUS_SQL);
    }

    /**
     * 全平台近 N 天投递趋势（application_svc.applications 按 Asia/Shanghai 本地日期分组）。
     */
    public List<DailyCount> applicationTrend(LocalDate from, LocalDate to) {
        return jdbcTemplate.query(APPLICATION_TREND_SQL, (rs, rowNum) ->
                new DailyCount(rs.getString("d"), rs.getLong("cnt")), from, to);
    }

    /**
     * 全平台近 N 天新增职位趋势（job_svc.jobs 按 created_at 的 Asia/Shanghai 本地日期分组）。
     */
    public List<DailyCount> jobTrend(LocalDate from, LocalDate to) {
        return jdbcTemplate.query(JOB_TREND_SQL, (rs, rowNum) ->
                new DailyCount(rs.getString("d"), rs.getLong("cnt")), from, to);
    }

    // ------------------------------------------------------------------
    // 管理端操作日志聚合（ADM-SYS-03，M4_CONTRACTS §3.2）
    // ------------------------------------------------------------------

    /**
     * 操作日志聚合总数：{@code type} 为 null 统计全部来源，否则只统计该来源。
     */
    public long auditLogCount(String type) {
        String sql = "SELECT count(*) FROM (" + auditUnionSql(type) + ") audit_logs";
        Long count = jdbcTemplate.queryForObject(sql, Long.class);
        return count == null ? 0L : count;
    }

    /**
     * 操作日志聚合分页：UNION ALL 后统一按 {@code created_at DESC, log_type ASC, row_id DESC} 排序，
     * 全局 LIMIT / OFFSET 保证跨源分页正确。
     */
    public List<AuditLogRow> auditLogPage(String type, int limit, long offset) {
        String sql = auditUnionSql(type)
                + " ORDER BY created_at DESC, log_type ASC, row_id DESC LIMIT ? OFFSET ?";
        List<AuditLogRow> rows = jdbcTemplate.query(sql, AUDIT_ROW_MAPPER, limit, offset);
        return rows == null ? List.of() : rows;
    }

    /**
     * 单来源查询（UNION 查询异常时的兜底路径：按来源分别取数，由 service 归并排序后内存分页）；
     * 每来源最多取 {@value #AUDIT_LOG_SOURCE_LIMIT} 条，避免降级时全表加载。
     */
    public List<AuditLogRow> auditLogRowsBySource(String type) {
        String sql = auditSourceSql(type) + " ORDER BY created_at DESC, row_id DESC LIMIT " + AUDIT_LOG_SOURCE_LIMIT;
        List<AuditLogRow> rows = jdbcTemplate.query(sql, AUDIT_ROW_MAPPER);
        return rows == null ? List.of() : rows;
    }

    /**
     * 单个来源的统一列 SELECT（不含 ORDER BY）；未知类型抛出 {@link IllegalArgumentException}。
     */
    private static String auditSourceSql(String type) {
        return switch (type) {
            case LOG_TYPE_COMPANY_AUDIT -> AUDIT_SOURCE_COMPANY_AUDIT;
            case LOG_TYPE_JOB_REVIEW -> AUDIT_SOURCE_JOB_REVIEW;
            case LOG_TYPE_REPORT_HANDLE -> AUDIT_SOURCE_REPORT_HANDLE;
            case LOG_TYPE_USER_STATUS -> AUDIT_SOURCE_USER_STATUS;
            case LOG_TYPE_USER_WARN -> AUDIT_SOURCE_USER_WARN;
            case LOG_TYPE_ADMIN_OP -> AUDIT_SOURCE_ADMIN_OP;
            case LOG_TYPE_TALENT_AUDIT -> AUDIT_SOURCE_TALENT_AUDIT;
            default -> throw new IllegalArgumentException("未知操作日志类型: " + type);
        };
    }

    /**
     * 聚合 SELECT：type 为 null 时全部来源 UNION ALL；否则仅该来源。
     */
    private static String auditUnionSql(String type) {
        if (type != null) {
            return auditSourceSql(type);
        }
        return AUDIT_LOG_TYPES.stream()
                .map(AnalyticsRepository::auditSourceSql)
                .collect(Collectors.joining("\nUNION ALL\n"));
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /**
     * 执行「两列（key, count）」分组查询并合并为有序 Map（忽略 key 为 null 的行）。
     */
    private Map<String, Long> queryKeyCounts(String sql, Object... args) {
        RowMapper<KeyCount> mapper = (rs, rowNum) -> new KeyCount(rs.getString(1), rs.getLong(2));
        List<KeyCount> rows = (args == null || args.length == 0)
                ? jdbcTemplate.query(sql, mapper)
                : jdbcTemplate.query(sql, mapper, args);
        Map<String, Long> counts = new LinkedHashMap<>();
        if (rows != null) {
            for (KeyCount row : rows) {
                if (row != null && row.key() != null) {
                    counts.merge(row.key(), row.count(), Long::sum);
                }
            }
        }
        return counts;
    }

    // ------------------------------------------------------------------
    // 查询行（内部原始结果；服务层映射为对外 DTO）
    // ------------------------------------------------------------------

    /** 职位统计行。 */
    public record JobStats(long total, long published, long reviewing, long paused, long offline) {
        public static final JobStats EMPTY = new JobStats(0, 0, 0, 0, 0);
    }

    /** Offer 统计行。 */
    public record OfferStats(long total, long accepted, long declined, long expired, long sent) {
        public static final OfferStats EMPTY = new OfferStats(0, 0, 0, 0, 0);
    }

    /** 面试邀约统计行（HR：含 report_ready）。 */
    public record InterviewStats(long total, long completed, long reportReady) {
        public static final InterviewStats EMPTY = new InterviewStats(0, 0, 0);
    }

    /** 面试邀约统计行（ADMIN：仅 total/completed）。 */
    public record InterviewTotals(long total, long completed) {
        public static final InterviewTotals EMPTY = new InterviewTotals(0, 0);
    }

    /** 投递统计行（HR：总数 / match DONE 数 / DONE 平均分 / 各状态计数）。 */
    public record ApplicationAggregate(long total, long matchDone, Double avgMatchScore,
                                       Map<String, Long> statusCounts) {
        public static final ApplicationAggregate EMPTY = new ApplicationAggregate(0, 0, null, Map.of());
    }

    /** 按日计数行（date 为 Asia/Shanghai 本地日期 {@code YYYY-MM-DD}）。 */
    public record DailyCount(String date, long count) {
    }

    /** 分组计数行（两列查询：key / count）。 */
    public record KeyCount(String key, long count) {
    }

    /**
     * 操作日志聚合原始行（七个来源 UNION ALL 后的统一列；服务层映射为 {@code AuditLogItem}）。
     * 说明：{@code reason} 列对 USER_STATUS / USER_WARN 来源承载 {@code admin_operations.detail}，
     * 对 ADMIN_OP 来源承载 {@code admin_audit_events.detail}，对 TALENT_AUDIT 来源承载 {@code talent_audit_events.summary}；
     * {@code jobId} / {@code jobTitle} 仅 REPORT_HANDLE 来源有值；
     * {@code targetType} 仅 TALENT_AUDIT 来源有值（承载表内 target_type），其余来源为 null 由服务层按 logType 推导。
     */
    public record AuditLogRow(
            String logType,
            long rowId,
            Long actorId,
            long targetId,
            String action,
            String reason,
            String riskLevel,
            String note,
            Long jobId,
            String jobTitle,
            Instant createdAt,
            String targetType
    ) {
        /** 兼容无独立 targetType 的 11 参构造（targetType 置 null，按 logType 推导对象类型）。 */
        public AuditLogRow(String logType, long rowId, Long actorId, long targetId, String action,
                           String reason, String riskLevel, String note, Long jobId, String jobTitle,
                           Instant createdAt) {
            this(logType, rowId, actorId, targetId, action, reason, riskLevel, note, jobId, jobTitle,
                    createdAt, null);
        }
    }

    /** 投递汇总查询内部行。 */
    private record ApplicationSummary(long total, long matchDone, Double avgMatchScore) {
    }
}
