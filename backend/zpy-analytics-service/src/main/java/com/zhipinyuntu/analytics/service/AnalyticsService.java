package com.zhipinyuntu.analytics.service;

import com.zhipinyuntu.analytics.client.AiInsightClient;
import com.zhipinyuntu.analytics.client.CompanyClient;
import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.ForecastResponse;
import com.zhipinyuntu.analytics.dto.HrDashboardResponse;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.analytics.dto.JobStats;
import com.zhipinyuntu.analytics.dto.OfferStats;
import com.zhipinyuntu.analytics.dto.TrendPoint;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository.DailyCount;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 数据统计与 AI 洞察服务（M3_CONTRACTS §2）。
 *
 * <ul>
 *   <li>HR 看板 / 洞察：通过 company-service {@code /mine} 取本企业 companyId，按 company_id 过滤统计；
 *       无公司返回全 0 指标（不报错）。</li>
 *   <li>ADMIN 看板 / 洞察：全平台只读跨 schema 统计。</li>
 *   <li>降级：单段查询异常仅该段返回 0/空并记日志，不整体 500；AI 调用失败映射 50001（超时）/ 60003。</li>
 *   <li>日期统一按 Asia/Shanghai 计算（近 7 天含今天，缺失日补 0）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class AnalyticsService {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsService.class);

    /** 统计时区（日期分组与「今天」均按 Asia/Shanghai）。 */
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 趋势天数（含今天）。 */
    static final int TREND_DAYS = 7;
    /** 预测分析统计窗口天数（含今天，M8_CONTRACTS §4.2 近 30 天趋势）。 */
    static final int FORECAST_TREND_DAYS = 30;
    /** AI 洞察分析范围（M3_CONTRACTS §5 AI-ANL-01）。 */
    static final String SCOPE_HR = "HR";
    static final String SCOPE_PLATFORM = "PLATFORM";

    /** 投递状态全集（application_svc.applications.status 约束；statusCounts 补齐为 0 的键）。 */
    static final List<String> APPLICATION_STATUSES = List.of(
            "SUBMITTED", "MATCHING", "TO_REVIEW", "CHATTING", "INVITED", "INTERVIEWING",
            "INTERVIEW_DONE", "OFFER_SENT", "ACCEPTED", "DECLINED", "OFFER_EXPIRED", "REJECTED");

    private final AnalyticsRepository repository;
    private final CompanyClient companyClient;
    private final AiInsightClient aiInsightClient;
    private final Clock clock;

    @Autowired
    public AnalyticsService(AnalyticsRepository repository, CompanyClient companyClient,
                            AiInsightClient aiInsightClient) {
        this(repository, companyClient, aiInsightClient, Clock.system(ZONE));
    }

    /**
     * 可注入时钟的构造（供单测固定「今天」）。
     */
    AnalyticsService(AnalyticsRepository repository, CompanyClient companyClient,
                     AiInsightClient aiInsightClient, Clock clock) {
        this.repository = repository;
        this.companyClient = companyClient;
        this.aiInsightClient = aiInsightClient;
        this.clock = clock;
    }

    // ------------------------------------------------------------------
    // HR（role=HR，本企业通过 company /mine 解析）
    // ------------------------------------------------------------------

    /**
     * HR 招聘数据看板（M3_CONTRACTS §2）：无公司返回全 0 指标；单段查询失败降级为 0/空并记日志。
     */
    public HrDashboardResponse hrDashboard(String authorization) {
        Long companyId = companyClient.getCompanyId(authorization);
        LocalDate today = LocalDate.now(clock);
        if (companyId == null || companyId <= 0) {
            return emptyHrDashboard(today);
        }
        return buildHrDashboard(companyId, today);
    }

    /**
     * HR AI 招聘分析洞察：取 hr/dashboard 同口径统计数据调 AI（scope=HR）。
     */
    public InsightResponse hrInsight(String authorization) {
        HrDashboardResponse stats = hrDashboard(authorization);
        return aiInsightClient.insight(SCOPE_HR, stats);
    }

    /**
     * HR AI 趋势预测（M8_CONTRACTS §4.2 / HR-ANA-03）：组装真实统计（hrDashboard 同口径数据 +
     * 近 30 天投递 / 新增职位趋势 + Offer 平均响应天数）调 AI（scope=HR），返回 AI 响应体原样。
     * 无公司时按全 0 看板 + 空趋势 / null 响应天数组装（不查询统计表）。
     */
    public ForecastResponse hrForecast(String authorization) {
        Long companyId = companyClient.getCompanyId(authorization);
        LocalDate today = LocalDate.now(clock);
        boolean hasCompany = companyId != null && companyId > 0;
        HrDashboardResponse dashboard = hasCompany ? buildHrDashboard(companyId, today) : emptyHrDashboard(today);
        LocalDate from = today.minusDays(FORECAST_TREND_DAYS - 1);
        List<DailyCount> appTrend = List.of();
        List<DailyCount> jobTrend = List.of();
        Double avgOfferResponseDays = null;
        if (hasCompany) {
            appTrend = safe("application trend 30d(companyId=" + companyId + ")",
                    () -> repository.hrApplicationTrend(companyId, from, today), List.of());
            jobTrend = safe("job trend 30d(companyId=" + companyId + ")",
                    () -> repository.hrJobTrend(companyId, from, today), List.of());
            Double rawAvgDays = safe("offers avg response days(companyId=" + companyId + ")",
                    () -> repository.hrAvgOfferResponseDays(companyId), null);
            avgOfferResponseDays = roundScore(rawAvgDays);
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("jobs", dashboard.jobs());
        stats.put("applications", dashboard.applications());
        stats.put("interviews", dashboard.interviews());
        stats.put("offers", dashboard.offers());
        stats.put("conversion", dashboard.conversion());
        stats.put("trend", dashboard.trend());
        stats.put("recentApplications", dailySeries(appTrend, from, today, "applications"));
        stats.put("recentJobs", dailySeries(jobTrend, from, today, "jobs"));
        stats.put("avgOfferResponseDays", avgOfferResponseDays);
        return aiInsightClient.forecast(SCOPE_HR, stats);
    }

    private HrDashboardResponse buildHrDashboard(long companyId, LocalDate today) {
        LocalDate from = today.minusDays(TREND_DAYS - 1);

        AnalyticsRepository.JobStats rawJobs = safe("job_svc.jobs(companyId=" + companyId + ")",
                () -> repository.hrJobs(companyId), AnalyticsRepository.JobStats.EMPTY);
        AnalyticsRepository.ApplicationAggregate rawApplications = safe(
                "application_svc.applications(companyId=" + companyId + ")",
                () -> repository.hrApplications(companyId), AnalyticsRepository.ApplicationAggregate.EMPTY);
        AnalyticsRepository.InterviewStats rawInterviews = safe(
                "application_svc.interview_invites(companyId=" + companyId + ")",
                () -> repository.hrInterviews(companyId), AnalyticsRepository.InterviewStats.EMPTY);
        AnalyticsRepository.OfferStats rawOffers = safe("application_svc.offers(companyId=" + companyId + ")",
                () -> repository.hrOffers(companyId), AnalyticsRepository.OfferStats.EMPTY);
        long invitedApplications = safe("application_svc.interview_invites distinct application_id(companyId="
                + companyId + ")", () -> repository.hrInvitedApplications(companyId), 0L);
        List<DailyCount> trendCounts = safe("application trend(companyId=" + companyId + ")",
                () -> repository.hrApplicationTrend(companyId, from, today), List.of());

        JobStats jobs = new JobStats(rawJobs.total(), rawJobs.published(), rawJobs.reviewing(),
                rawJobs.paused(), rawJobs.offline());
        HrDashboardResponse.ApplicationStats applications = new HrDashboardResponse.ApplicationStats(
                rawApplications.total(),
                zeroFilled(rawApplications.statusCounts(), APPLICATION_STATUSES),
                rawApplications.matchDone(),
                roundScore(rawApplications.avgMatchScore()));
        HrDashboardResponse.InterviewStats interviews = new HrDashboardResponse.InterviewStats(
                rawInterviews.total(), rawInterviews.completed(), rawInterviews.reportReady());
        OfferStats offers = new OfferStats(rawOffers.total(), rawOffers.accepted(), rawOffers.declined(),
                rawOffers.expired(), rawOffers.sent());
        // 转化率：applyToInterviewRate = 有邀约的投递数 / 投递总数 * 100；
        //        interviewToOfferRate = Offer 数 / 有邀约的投递数 * 100（分母 0 时 0）。
        HrDashboardResponse.Conversion conversion = new HrDashboardResponse.Conversion(
                rate(invitedApplications, rawApplications.total()),
                rate(rawOffers.total(), invitedApplications));
        return new HrDashboardResponse(jobs, applications, interviews, offers,
                buildHrTrend(trendCounts, today), conversion);
    }

    private HrDashboardResponse emptyHrDashboard(LocalDate today) {
        return new HrDashboardResponse(
                new JobStats(0, 0, 0, 0, 0),
                new HrDashboardResponse.ApplicationStats(0, zeroFilled(Map.of(), APPLICATION_STATUSES), 0, null),
                new HrDashboardResponse.InterviewStats(0, 0, 0),
                new OfferStats(0, 0, 0, 0, 0),
                buildHrTrend(List.of(), today),
                new HrDashboardResponse.Conversion(0.0, 0.0));
    }

    private static List<TrendPoint> buildHrTrend(List<DailyCount> counts, LocalDate today) {
        Map<String, Long> byDate = toDateMap(counts);
        List<TrendPoint> points = new ArrayList<>(TREND_DAYS);
        for (int i = TREND_DAYS - 1; i >= 0; i--) {
            String date = today.minusDays(i).toString();
            points.add(new TrendPoint(date, byDate.getOrDefault(date, 0L)));
        }
        return points;
    }

    // ------------------------------------------------------------------
    // ADMIN（role=ADMIN，全平台）
    // ------------------------------------------------------------------

    /**
     * 平台运营数据看板（M3_CONTRACTS §2）：单段查询失败降级为 0/空并记日志，不整体 500。
     */
    public AdminDashboardResponse adminDashboard() {
        LocalDate today = LocalDate.now(clock);
        LocalDate from = today.minusDays(TREND_DAYS - 1);

        Map<String, Long> roleCounts = safe("user_svc.users", repository::userRoleCounts, Map.of());
        Map<String, Long> certCounts = safe("company_svc.companies", repository::companyCertStatusCounts, Map.of());
        Map<String, Long> jobCounts = safe("job_svc.jobs", repository::jobStatusCounts, Map.of());
        Map<String, Long> appCounts = safe("application_svc.applications",
                repository::applicationStatusCounts, Map.of());
        AnalyticsRepository.InterviewTotals interviewTotals = safe("application_svc.interview_invites",
                repository::interviewTotals, AnalyticsRepository.InterviewTotals.EMPTY);
        AnalyticsRepository.OfferStats rawOffers = safe("application_svc.offers",
                repository::offerTotals, AnalyticsRepository.OfferStats.EMPTY);
        Map<String, Long> hubCounts = safe("hub_svc.hub_tasks", repository::hubStatusCounts, Map.of());
        List<DailyCount> appTrendCounts = safe("application trend(platform)",
                () -> repository.applicationTrend(from, today), List.of());
        List<DailyCount> jobTrendCounts = safe("job trend(platform)",
                () -> repository.jobTrend(from, today), List.of());

        AdminDashboardResponse.Users users = new AdminDashboardResponse.Users(
                countOf(roleCounts, "SEEKER"), countOf(roleCounts, "HR"), countOf(roleCounts, "ADMIN"));
        AdminDashboardResponse.Companies companies = new AdminDashboardResponse.Companies(
                sum(certCounts), countOf(certCounts, "APPROVED"), countOf(certCounts, "REVIEWING"),
                countOf(certCounts, "REJECTED"));
        JobStats jobs = new JobStats(sum(jobCounts), countOf(jobCounts, "PUBLISHED"), countOf(jobCounts, "REVIEWING"),
                countOf(jobCounts, "PAUSED"), countOf(jobCounts, "OFFLINE"));
        AdminDashboardResponse.Applications applications = new AdminDashboardResponse.Applications(
                sum(appCounts), zeroFilled(appCounts, APPLICATION_STATUSES));
        AdminDashboardResponse.Interviews interviews = new AdminDashboardResponse.Interviews(
                interviewTotals.total(), interviewTotals.completed());
        OfferStats offers = new OfferStats(rawOffers.total(), rawOffers.accepted(), rawOffers.declined(),
                rawOffers.expired(), rawOffers.sent());
        long done = countOf(hubCounts, "DONE");
        long failed = countOf(hubCounts, "FAILED");
        AdminDashboardResponse.Hub hub = new AdminDashboardResponse.Hub(done, failed,
                countOf(hubCounts, "RUNNING"), countOf(hubCounts, "PENDING"), rate(failed, done + failed));

        return new AdminDashboardResponse(users, companies, jobs, applications, interviews, offers, hub,
                buildAdminTrend(appTrendCounts, jobTrendCounts, today));
    }

    /**
     * 平台 AI 运营分析洞察：取 admin/dashboard 同口径统计数据调 AI（scope=PLATFORM）。
     */
    public InsightResponse adminInsight() {
        AdminDashboardResponse stats = adminDashboard();
        return aiInsightClient.insight(SCOPE_PLATFORM, stats);
    }

    /**
     * 平台 AI 趋势预测（M8_CONTRACTS §4.2 / AI-ANL-02）：组装真实统计（adminDashboard 同口径数据 +
     * 近 30 天投递 / 新增职位趋势）调 AI（scope=PLATFORM），返回 AI 响应体原样。
     */
    public ForecastResponse adminForecast() {
        LocalDate today = LocalDate.now(clock);
        AdminDashboardResponse dashboard = adminDashboard();
        LocalDate from = today.minusDays(FORECAST_TREND_DAYS - 1);
        List<DailyCount> appTrend = safe("application trend 30d(platform)",
                () -> repository.applicationTrend(from, today), List.of());
        List<DailyCount> jobTrend = safe("job trend 30d(platform)",
                () -> repository.jobTrend(from, today), List.of());
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("users", dashboard.users());
        stats.put("companies", dashboard.companies());
        stats.put("jobs", dashboard.jobs());
        stats.put("applications", dashboard.applications());
        stats.put("interviews", dashboard.interviews());
        stats.put("offers", dashboard.offers());
        stats.put("hub", dashboard.hub());
        stats.put("trend", dashboard.trend());
        stats.put("recentApplications", dailySeries(appTrend, from, today, "applications"));
        stats.put("recentJobs", dailySeries(jobTrend, from, today, "jobs"));
        return aiInsightClient.forecast(SCOPE_PLATFORM, stats);
    }

    /**
     * 近 N 天逐日序列（含起止日、缺失日补 0），每点为 {@code {date, <valueKey>}}（保持日期升序）。
     */
    private static List<Map<String, Object>> dailySeries(List<DailyCount> counts, LocalDate from, LocalDate to,
                                                         String valueKey) {
        Map<String, Long> byDate = toDateMap(counts);
        List<Map<String, Object>> series = new ArrayList<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            String key = date.toString();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", key);
            point.put(valueKey, byDate.getOrDefault(key, 0L));
            series.add(point);
        }
        return series;
    }

    private static List<AdminDashboardResponse.TrendPoint> buildAdminTrend(List<DailyCount> appCounts,
                                                                           List<DailyCount> jobCounts,
                                                                           LocalDate today) {
        Map<String, Long> appsByDate = toDateMap(appCounts);
        Map<String, Long> jobsByDate = toDateMap(jobCounts);
        List<AdminDashboardResponse.TrendPoint> points = new ArrayList<>(TREND_DAYS);
        for (int i = TREND_DAYS - 1; i >= 0; i--) {
            String date = today.minusDays(i).toString();
            points.add(new AdminDashboardResponse.TrendPoint(date, appsByDate.getOrDefault(date, 0L),
                    jobsByDate.getOrDefault(date, 0L)));
        }
        return points;
    }

    // ------------------------------------------------------------------
    // 数值工具（包内可见，便于单测直接覆盖除零/舍入）
    // ------------------------------------------------------------------

    /**
     * 百分比（0-100，四舍五入保留 1 位小数）；分母 &lt;= 0 时返回 0.0。
     */
    static double rate(long numerator, long denominator) {
        if (denominator <= 0 || numerator <= 0) {
            return 0.0;
        }
        return BigDecimal.valueOf(numerator)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(denominator), 1, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /**
     * 平均匹配分：保留 1 位小数；无数据（null/NaN/Infinity）返回 null。
     */
    static Double roundScore(Double average) {
        if (average == null || average.isNaN() || average.isInfinite()) {
            return null;
        }
        return BigDecimal.valueOf(average).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    /**
     * 状态计数补齐：先按已知状态全集填 0（保持固定顺序），再合并查询结果（未知状态追加在后）。
     */
    static Map<String, Long> zeroFilled(Map<String, Long> counts, List<String> knownKeys) {
        Map<String, Long> result = new LinkedHashMap<>();
        for (String key : knownKeys) {
            result.put(key, 0L);
        }
        if (counts != null) {
            counts.forEach((key, value) -> {
                if (key != null) {
                    result.put(key, value == null ? 0L : value);
                }
            });
        }
        return result;
    }

    private static Map<String, Long> toDateMap(List<DailyCount> counts) {
        Map<String, Long> map = new LinkedHashMap<>();
        if (counts != null) {
            for (DailyCount row : counts) {
                if (row != null && row.date() != null) {
                    map.merge(row.date(), row.count(), Long::sum);
                }
            }
        }
        return map;
    }

    private static long countOf(Map<String, Long> counts, String key) {
        if (counts == null) {
            return 0L;
        }
        Long value = counts.get(key);
        return value == null ? 0L : value;
    }

    private static long sum(Map<String, Long> counts) {
        long total = 0L;
        if (counts != null) {
            for (Long value : counts.values()) {
                if (value != null) {
                    total += value;
                }
            }
        }
        return total;
    }

    /**
     * 单段降级：查询异常仅该段返回 fallback 并记 warn 日志（不整体 500）。
     */
    private static <T> T safe(String section, Supplier<T> supplier, T fallback) {
        try {
            T value = supplier.get();
            return value == null ? fallback : value;
        } catch (RuntimeException ex) {
            log.warn("统计数据查询失败，该段降级为默认值 section={}: {}", section, ex.toString());
            return fallback;
        }
    }
}
