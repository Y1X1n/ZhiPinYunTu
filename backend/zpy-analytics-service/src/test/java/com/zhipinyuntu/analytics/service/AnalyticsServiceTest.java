package com.zhipinyuntu.analytics.service;

import com.zhipinyuntu.analytics.client.AiInsightClient;
import com.zhipinyuntu.analytics.client.CompanyClient;
import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.ForecastResponse;
import com.zhipinyuntu.analytics.dto.HrDashboardResponse;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.analytics.dto.JobStats;
import com.zhipinyuntu.analytics.dto.OfferStats;
import com.zhipinyuntu.analytics.repository.AnalyticsRepository;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AnalyticsService 单测（Mockito 隔离 Repository / CompanyClient / AiInsightClient，固定时钟 2026-12-21 Asia/Shanghai）：
 * HR 指标映射与转化率、除零、趋势补 0、无公司全 0、单段降级、ADMIN 聚合与 hub 失败率、AI 洞察转发与失败映射（50001 / 60003）。
 */
@ExtendWith(MockitoExtension.class)
class AnalyticsServiceTest {

    private static final long COMPANY_ID = 5L;
    private static final String AUTH = "Bearer hr-token";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    private static final LocalDate FROM = LocalDate.of(2026, 12, 15);
    /** 预测统计窗口起点：TODAY - 29 天。 */
    private static final LocalDate FROM_30 = LocalDate.of(2026, 11, 22);

    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-12-21T02:00:00Z"), ZoneId.of("Asia/Shanghai"));

    @Mock
    private AnalyticsRepository repository;
    @Mock
    private CompanyClient companyClient;
    @Mock
    private AiInsightClient aiInsightClient;

    private AnalyticsService service;

    @BeforeEach
    void setUp() {
        service = new AnalyticsService(repository, companyClient, aiInsightClient, fixedClock);
    }

    private void stubEmptyHrSections() {
        when(repository.hrJobs(COMPANY_ID)).thenReturn(AnalyticsRepository.JobStats.EMPTY);
        when(repository.hrApplications(COMPANY_ID)).thenReturn(AnalyticsRepository.ApplicationAggregate.EMPTY);
        when(repository.hrInterviews(COMPANY_ID)).thenReturn(AnalyticsRepository.InterviewStats.EMPTY);
        when(repository.hrOffers(COMPANY_ID)).thenReturn(AnalyticsRepository.OfferStats.EMPTY);
        when(repository.hrInvitedApplications(COMPANY_ID)).thenReturn(0L);
        when(repository.hrApplicationTrend(COMPANY_ID, FROM, TODAY)).thenReturn(List.of());
    }

    // ------------------------------------------------------------------
    // HR dashboard
    // ------------------------------------------------------------------

    @Test
    void hrDashboard_noCompany_returnsAllZeroDashboardWithoutQuerying() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(null);

        HrDashboardResponse res = service.hrDashboard(AUTH);

        assertThat(res.jobs()).isEqualTo(new JobStats(0, 0, 0, 0, 0));
        assertThat(res.applications().total()).isZero();
        assertThat(res.applications().matchDone()).isZero();
        assertThat(res.applications().avgMatchScore()).isNull();
        assertThat(res.applications().statusCounts()).hasSize(AnalyticsService.APPLICATION_STATUSES.size());
        assertThat(res.applications().statusCounts().values()).allMatch(v -> v == 0L);
        assertThat(res.interviews()).isEqualTo(new HrDashboardResponse.InterviewStats(0, 0, 0));
        assertThat(res.offers()).isEqualTo(new OfferStats(0, 0, 0, 0, 0));
        assertThat(res.conversion()).isEqualTo(new HrDashboardResponse.Conversion(0.0, 0.0));
        assertThat(res.trend()).hasSize(7);
        assertThat(res.trend().get(0).date()).isEqualTo("2026-12-15");
        assertThat(res.trend().get(6).date()).isEqualTo("2026-12-21");
        assertThat(res.trend()).allMatch(p -> p.applications() == 0L);
        verifyNoInteractions(repository, aiInsightClient);
    }

    @Test
    void hrDashboard_mapsMetricsComputesConversionAndZeroFillsTrend() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        when(repository.hrJobs(COMPANY_ID)).thenReturn(new AnalyticsRepository.JobStats(12, 5, 2, 1, 3));
        when(repository.hrApplications(COMPANY_ID)).thenReturn(new AnalyticsRepository.ApplicationAggregate(
                10, 6, 83.456, Map.of("SUBMITTED", 4L, "INTERVIEWING", 6L)));
        when(repository.hrInterviews(COMPANY_ID)).thenReturn(new AnalyticsRepository.InterviewStats(5, 3, 2));
        when(repository.hrOffers(COMPANY_ID)).thenReturn(new AnalyticsRepository.OfferStats(4, 1, 1, 1, 1));
        when(repository.hrInvitedApplications(COMPANY_ID)).thenReturn(4L);
        when(repository.hrApplicationTrend(COMPANY_ID, FROM, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-19", 2),
                new AnalyticsRepository.DailyCount("2026-12-21", 1)));

        HrDashboardResponse res = service.hrDashboard(AUTH);

        assertThat(res.jobs()).isEqualTo(new JobStats(12, 5, 2, 1, 3));
        assertThat(res.applications().total()).isEqualTo(10);
        assertThat(res.applications().matchDone()).isEqualTo(6);
        assertThat(res.applications().avgMatchScore()).isEqualTo(83.5);
        assertThat(res.applications().statusCounts())
                .hasSize(12)
                .containsEntry("SUBMITTED", 4L)
                .containsEntry("INTERVIEWING", 6L)
                .containsEntry("REJECTED", 0L);
        assertThat(res.interviews()).isEqualTo(new HrDashboardResponse.InterviewStats(5, 3, 2));
        assertThat(res.offers()).isEqualTo(new OfferStats(4, 1, 1, 1, 1));
        // 近 7 天含今天（12-15 ~ 12-21），缺失日补 0：12-19=2、12-21=1，其余 0
        assertThat(res.trend()).extracting("date").containsExactly(
                "2026-12-15", "2026-12-16", "2026-12-17", "2026-12-18",
                "2026-12-19", "2026-12-20", "2026-12-21");
        assertThat(res.trend()).extracting("applications").containsExactly(0L, 0L, 0L, 0L, 2L, 0L, 1L);
        // 4/10*100=40.0；4/4*100=100.0
        assertThat(res.conversion()).isEqualTo(new HrDashboardResponse.Conversion(40.0, 100.0));
    }

    @Test
    void hrDashboard_zeroDenominatorsYieldZeroRates() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        stubEmptyHrSections();

        HrDashboardResponse res = service.hrDashboard(AUTH);

        assertThat(res.conversion()).isEqualTo(new HrDashboardResponse.Conversion(0.0, 0.0));
        assertThat(res.applications().avgMatchScore()).isNull();
        assertThat(res.trend()).hasSize(7);
        assertThat(res.trend()).allMatch(p -> p.applications() == 0L);
    }

    @Test
    void hrDashboard_singleSectionFailureDegradesOnlyThatSection() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        when(repository.hrJobs(COMPANY_ID)).thenThrow(new DataAccessResourceFailureException("job_svc.jobs missing"));
        when(repository.hrApplications(COMPANY_ID)).thenReturn(new AnalyticsRepository.ApplicationAggregate(
                4, 2, 90.0, Map.of("SUBMITTED", 4L)));
        when(repository.hrInterviews(COMPANY_ID)).thenReturn(new AnalyticsRepository.InterviewStats(2, 1, 1));
        when(repository.hrOffers(COMPANY_ID)).thenReturn(new AnalyticsRepository.OfferStats(1, 0, 0, 0, 1));
        when(repository.hrInvitedApplications(COMPANY_ID)).thenReturn(1L);
        when(repository.hrApplicationTrend(COMPANY_ID, FROM, TODAY))
                .thenThrow(new DataAccessResourceFailureException("trend missing"));

        HrDashboardResponse res = service.hrDashboard(AUTH);

        // 失败段降级为 0，其余段正常
        assertThat(res.jobs()).isEqualTo(new JobStats(0, 0, 0, 0, 0));
        assertThat(res.applications().total()).isEqualTo(4);
        assertThat(res.interviews().completed()).isEqualTo(1);
        assertThat(res.offers().sent()).isEqualTo(1);
        assertThat(res.trend()).hasSize(7);
        assertThat(res.trend()).allMatch(p -> p.applications() == 0L);
        // 1/4*100=25.0；1/1*100=100.0
        assertThat(res.conversion()).isEqualTo(new HrDashboardResponse.Conversion(25.0, 100.0));
    }

    // ------------------------------------------------------------------
    // 数值工具
    // ------------------------------------------------------------------

    @Test
    void rateAndRoundScore_handleRoundingAndZeroDenominator() {
        assertThat(AnalyticsService.rate(1, 3)).isEqualTo(33.3);
        assertThat(AnalyticsService.rate(2, 3)).isEqualTo(66.7);
        assertThat(AnalyticsService.rate(1, 8)).isEqualTo(12.5);
        assertThat(AnalyticsService.rate(0, 5)).isZero();
        assertThat(AnalyticsService.rate(5, 0)).isZero();
        assertThat(AnalyticsService.roundScore(83.456)).isEqualTo(83.5);
        assertThat(AnalyticsService.roundScore(0.04)).isEqualTo(0.0);
        assertThat(AnalyticsService.roundScore(null)).isNull();
    }

    // ------------------------------------------------------------------
    // ADMIN dashboard
    // ------------------------------------------------------------------

    @Test
    void adminDashboard_aggregatesAllSectionsAndFillsTrend() {
        when(repository.userRoleCounts()).thenReturn(Map.of("SEEKER", 20L, "HR", 9L, "ADMIN", 1L));
        when(repository.companyCertStatusCounts()).thenReturn(Map.of(
                "DRAFT", 2L, "REVIEWING", 1L, "APPROVED", 4L, "REJECTED", 1L));
        when(repository.jobStatusCounts()).thenReturn(Map.of(
                "DRAFT", 2L, "PUBLISHED", 6L, "REVIEWING", 1L, "PAUSED", 1L, "OFFLINE", 2L));
        when(repository.applicationStatusCounts()).thenReturn(Map.of("SUBMITTED", 5L, "ACCEPTED", 2L));
        when(repository.interviewTotals()).thenReturn(new AnalyticsRepository.InterviewTotals(6, 4));
        when(repository.offerTotals()).thenReturn(new AnalyticsRepository.OfferStats(5, 2, 1, 1, 1));
        when(repository.hubStatusCounts()).thenReturn(Map.of(
                "DONE", 8L, "FAILED", 2L, "RUNNING", 1L, "PENDING", 3L));
        when(repository.applicationTrend(FROM, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-15", 3),
                new AnalyticsRepository.DailyCount("2026-12-21", 2)));
        when(repository.jobTrend(FROM, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-21", 1)));

        AdminDashboardResponse res = service.adminDashboard();

        assertThat(res.users()).isEqualTo(new AdminDashboardResponse.Users(20, 9, 1));
        assertThat(res.companies()).isEqualTo(new AdminDashboardResponse.Companies(8, 4, 1, 1));
        assertThat(res.jobs()).isEqualTo(new JobStats(12, 6, 1, 1, 2));
        assertThat(res.applications().total()).isEqualTo(7);
        assertThat(res.applications().statusCounts())
                .hasSize(12)
                .containsEntry("SUBMITTED", 5L)
                .containsEntry("ACCEPTED", 2L)
                .containsEntry("REJECTED", 0L);
        assertThat(res.interviews()).isEqualTo(new AdminDashboardResponse.Interviews(6, 4));
        assertThat(res.offers()).isEqualTo(new OfferStats(5, 2, 1, 1, 1));
        // 失败率 = 2 / (8 + 2) * 100 = 20.0
        assertThat(res.hub()).isEqualTo(new AdminDashboardResponse.Hub(8, 2, 1, 3, 20.0));
        assertThat(res.trend()).hasSize(7);
        assertThat(res.trend().get(0)).isEqualTo(
                new AdminDashboardResponse.TrendPoint("2026-12-15", 3, 0));
        assertThat(res.trend().get(6)).isEqualTo(
                new AdminDashboardResponse.TrendPoint("2026-12-21", 2, 1));
        assertThat(res.trend().subList(1, 6)).allMatch(p -> p.applications() == 0L && p.jobs() == 0L);
    }

    @Test
    void adminDashboard_sectionFailuresDegradeToZeroAndEmpty() {
        when(repository.userRoleCounts())
                .thenThrow(new DataAccessResourceFailureException("user_svc.users missing"));
        when(repository.companyCertStatusCounts()).thenReturn(Map.of("APPROVED", 2L));
        when(repository.jobStatusCounts()).thenReturn(Map.of("PUBLISHED", 3L));
        when(repository.applicationStatusCounts()).thenReturn(Map.of("SUBMITTED", 5L));
        when(repository.interviewTotals()).thenThrow(new RuntimeException("interview table missing"));
        when(repository.offerTotals()).thenReturn(new AnalyticsRepository.OfferStats(1, 1, 0, 0, 0));
        when(repository.hubStatusCounts()).thenThrow(new RuntimeException("hub_svc.hub_tasks missing"));
        when(repository.applicationTrend(FROM, TODAY)).thenThrow(new RuntimeException("trend missing"));
        when(repository.jobTrend(FROM, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-20", 4)));

        AdminDashboardResponse res = service.adminDashboard();

        assertThat(res.users()).isEqualTo(new AdminDashboardResponse.Users(0, 0, 0));
        assertThat(res.companies()).isEqualTo(new AdminDashboardResponse.Companies(2, 2, 0, 0));
        assertThat(res.jobs()).isEqualTo(new JobStats(3, 3, 0, 0, 0));
        assertThat(res.applications().total()).isEqualTo(5);
        assertThat(res.interviews()).isEqualTo(new AdminDashboardResponse.Interviews(0, 0));
        assertThat(res.offers()).isEqualTo(new OfferStats(1, 1, 0, 0, 0));
        assertThat(res.hub()).isEqualTo(new AdminDashboardResponse.Hub(0, 0, 0, 0, 0.0));
        assertThat(res.trend()).hasSize(7);
        assertThat(res.trend().get(5)).isEqualTo(
                new AdminDashboardResponse.TrendPoint("2026-12-20", 0, 4));
        assertThat(res.trend()).allMatch(p -> p.applications() == 0L);
    }

    @Test
    void adminDashboard_hubFailRateRoundsToOneDecimalAndZeroWhenNothingFinished() {
        when(repository.hubStatusCounts()).thenReturn(Map.of("DONE", 2L, "FAILED", 1L, "PENDING", 1L));

        AdminDashboardResponse res = service.adminDashboard();

        assertThat(res.hub()).isEqualTo(new AdminDashboardResponse.Hub(2, 1, 0, 1, 33.3));

        when(repository.hubStatusCounts()).thenReturn(Map.of("PENDING", 4L));
        AdminDashboardResponse res2 = service.adminDashboard();

        assertThat(res2.hub()).isEqualTo(new AdminDashboardResponse.Hub(0, 0, 0, 4, 0.0));
    }

    // ------------------------------------------------------------------
    // AI insight（HR / ADMIN）
    // ------------------------------------------------------------------

    @Test
    void hrInsight_forwardsDashboardStatsWithScopeHrAndReturnsAiResult() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        when(repository.hrJobs(COMPANY_ID)).thenReturn(new AnalyticsRepository.JobStats(3, 2, 0, 1, 0));
        when(repository.hrApplications(COMPANY_ID)).thenReturn(new AnalyticsRepository.ApplicationAggregate(
                2, 1, 80.0, Map.of("SUBMITTED", 2L)));
        when(repository.hrInterviews(COMPANY_ID)).thenReturn(new AnalyticsRepository.InterviewStats(1, 0, 0));
        when(repository.hrOffers(COMPANY_ID)).thenReturn(new AnalyticsRepository.OfferStats(0, 0, 0, 0, 0));
        when(repository.hrInvitedApplications(COMPANY_ID)).thenReturn(1L);
        when(repository.hrApplicationTrend(COMPANY_ID, FROM, TODAY)).thenReturn(List.of());
        InsightResponse aiResponse = new InsightResponse("整体良好", List.of("亮点1", "亮点2"), List.of("建议1", "建议2"));
        when(aiInsightClient.insight(eq("HR"), any())).thenReturn(aiResponse);

        InsightResponse res = service.hrInsight(AUTH);

        assertThat(res).isSameAs(aiResponse);
        ArgumentCaptor<Object> statsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(aiInsightClient).insight(eq("HR"), statsCaptor.capture());
        assertThat(statsCaptor.getValue()).isInstanceOf(HrDashboardResponse.class);
        HrDashboardResponse stats = (HrDashboardResponse) statsCaptor.getValue();
        assertThat(stats.jobs().total()).isEqualTo(3);
        assertThat(stats.applications().avgMatchScore()).isEqualTo(80.0);
        assertThat(stats.trend()).hasSize(7);
        // 1/2*100=50.0；0/1*100=0.0
        assertThat(stats.conversion()).isEqualTo(new HrDashboardResponse.Conversion(50.0, 0.0));
    }

    @Test
    void hrInsight_noCompany_forwardsAllZeroDashboardToAi() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(null);
        InsightResponse aiResponse = new InsightResponse("暂无数据", List.of("h"), List.of("s"));
        when(aiInsightClient.insight(eq("HR"), any())).thenReturn(aiResponse);

        InsightResponse res = service.hrInsight(AUTH);

        assertThat(res).isSameAs(aiResponse);
        ArgumentCaptor<Object> statsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(aiInsightClient).insight(eq("HR"), statsCaptor.capture());
        HrDashboardResponse stats = (HrDashboardResponse) statsCaptor.getValue();
        assertThat(stats.jobs().total()).isZero();
        assertThat(stats.trend()).hasSize(7);
        assertThat(stats.trend()).allMatch(p -> p.applications() == 0L);
        verifyNoInteractions(repository);
    }

    @Test
    void hrInsight_aiFailurePropagates60003() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        stubEmptyHrSections();
        when(aiInsightClient.insight(eq("HR"), any()))
                .thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> service.hrInsight(AUTH))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    @Test
    void hrInsight_aiTimeoutPropagates50001() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        stubEmptyHrSections();
        when(aiInsightClient.insight(eq("HR"), any()))
                .thenThrow(new BizException(CommonErrorCode.AI_TIMEOUT));

        assertThatThrownBy(() -> service.hrInsight(AUTH))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(50001));
    }

    @Test
    void adminInsight_forwardsAdminDashboardWithScopePlatform() {
        when(repository.userRoleCounts()).thenReturn(Map.of("SEEKER", 5L));
        when(repository.hubStatusCounts()).thenReturn(Map.of("DONE", 4L, "FAILED", 1L));
        InsightResponse aiResponse = new InsightResponse("平台运行稳健", List.of("h1", "h2"), List.of("s1", "s2"));
        when(aiInsightClient.insight(eq("PLATFORM"), any())).thenReturn(aiResponse);

        InsightResponse res = service.adminInsight();

        assertThat(res).isSameAs(aiResponse);
        ArgumentCaptor<Object> statsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(aiInsightClient).insight(eq("PLATFORM"), statsCaptor.capture());
        assertThat(statsCaptor.getValue()).isInstanceOf(AdminDashboardResponse.class);
        AdminDashboardResponse stats = (AdminDashboardResponse) statsCaptor.getValue();
        assertThat(stats.users().seekers()).isEqualTo(5);
        assertThat(stats.hub()).isEqualTo(new AdminDashboardResponse.Hub(4, 1, 0, 0, 20.0));
        assertThat(stats.trend()).hasSize(7);
    }

    @Test
    void adminInsight_aiFailurePropagates60003() {
        when(aiInsightClient.insight(eq("PLATFORM"), any()))
                .thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> service.adminInsight())
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    // ------------------------------------------------------------------
    // AI 趋势预测（M8 §4.2）
    // ------------------------------------------------------------------

    private static ForecastResponse forecastResponse() {
        return new ForecastResponse(
                "未来 30 天需求稳中有升",
                new ForecastResponse.Signal("RISING", 72, List.of("近30天投递上升", "职位发布活跃")),
                new ForecastResponse.Signal("MEDIUM", 55, List.of("面试转化率一般", "平均响应 2.4 天")),
                new ForecastResponse.TimeToHire(20, 14, 30, "基于历史面试与 Offer 周期"),
                new ForecastResponse.SupplyGap(1.2, "供需基本平衡"),
                List.of("高端岗位竞争加剧", "响应时长偏长"),
                List.of("加快初筛反馈", "优化职位描述"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> captureStats(Object captured) {
        assertThat(captured).isInstanceOf(Map.class);
        return (Map<String, Object>) captured;
    }

    @Test
    void hrForecast_assemblesDashboardStatsWith30DayTrendAndOfferResponseDays() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        when(repository.hrJobs(COMPANY_ID)).thenReturn(new AnalyticsRepository.JobStats(3, 2, 0, 1, 0));
        when(repository.hrApplications(COMPANY_ID)).thenReturn(new AnalyticsRepository.ApplicationAggregate(
                2, 1, 80.0, Map.of("SUBMITTED", 2L)));
        when(repository.hrInterviews(COMPANY_ID)).thenReturn(new AnalyticsRepository.InterviewStats(1, 0, 0));
        when(repository.hrOffers(COMPANY_ID)).thenReturn(new AnalyticsRepository.OfferStats(1, 1, 0, 0, 0));
        when(repository.hrInvitedApplications(COMPANY_ID)).thenReturn(1L);
        when(repository.hrApplicationTrend(COMPANY_ID, FROM, TODAY)).thenReturn(List.of());
        when(repository.hrApplicationTrend(COMPANY_ID, FROM_30, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-20", 3),
                new AnalyticsRepository.DailyCount("2026-11-22", 1)));
        when(repository.hrJobTrend(COMPANY_ID, FROM_30, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-21", 2)));
        when(repository.hrAvgOfferResponseDays(COMPANY_ID)).thenReturn(2.456);
        ForecastResponse aiResponse = forecastResponse();
        when(aiInsightClient.forecast(eq("HR"), any())).thenReturn(aiResponse);

        ForecastResponse res = service.hrForecast(AUTH);

        assertThat(res).isSameAs(aiResponse);
        ArgumentCaptor<Object> statsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(aiInsightClient).forecast(eq("HR"), statsCaptor.capture());
        Map<String, Object> stats = captureStats(statsCaptor.getValue());

        assertThat(stats.get("jobs")).isEqualTo(new JobStats(3, 2, 0, 1, 0));
        assertThat(stats.get("interviews")).isEqualTo(new HrDashboardResponse.InterviewStats(1, 0, 0));
        assertThat(stats.get("offers")).isEqualTo(new OfferStats(1, 1, 0, 0, 0));
        assertThat(stats.get("conversion")).isEqualTo(new HrDashboardResponse.Conversion(50.0, 100.0));
        assertThat((List<?>) stats.get("trend")).hasSize(7);
        // 近 30 天逐日序列：11-22 ~ 12-21 共 30 天，缺失日补 0
        List<Map<String, Object>> recentApplications = (List<Map<String, Object>>) stats.get("recentApplications");
        assertThat(recentApplications).hasSize(30);
        assertThat(recentApplications.get(0)).containsEntry("date", "2026-11-22").containsEntry("applications", 1L);
        assertThat(recentApplications.get(29)).containsEntry("date", "2026-12-21").containsEntry("applications", 0L);
        assertThat(recentApplications.get(28)).containsEntry("date", "2026-12-20").containsEntry("applications", 3L);
        List<Map<String, Object>> recentJobs = (List<Map<String, Object>>) stats.get("recentJobs");
        assertThat(recentJobs).hasSize(30);
        assertThat(recentJobs.get(29)).containsEntry("date", "2026-12-21").containsEntry("jobs", 2L);
        assertThat(recentJobs.get(0)).containsEntry("date", "2026-11-22").containsEntry("jobs", 0L);
        // 2.456 保留 1 位小数 → 2.5
        assertThat(stats.get("avgOfferResponseDays")).isEqualTo(2.5);
    }

    @Test
    void hrForecast_noCompany_forwardsZeroStatsWithoutRepositoryInteractions() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(null);
        ForecastResponse aiResponse = forecastResponse();
        when(aiInsightClient.forecast(eq("HR"), any())).thenReturn(aiResponse);

        ForecastResponse res = service.hrForecast(AUTH);

        assertThat(res).isSameAs(aiResponse);
        ArgumentCaptor<Object> statsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(aiInsightClient).forecast(eq("HR"), statsCaptor.capture());
        Map<String, Object> stats = captureStats(statsCaptor.getValue());
        assertThat(stats.get("jobs")).isEqualTo(new JobStats(0, 0, 0, 0, 0));
        assertThat((List<?>) stats.get("recentApplications")).hasSize(30);
        assertThat((List<?>) stats.get("recentJobs")).hasSize(30);
        assertThat(stats).containsKey("avgOfferResponseDays");
        assertThat(stats.get("avgOfferResponseDays")).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    void hrForecast_sectionFailuresDegradeInStats() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(COMPANY_ID);
        when(repository.hrJobs(COMPANY_ID)).thenThrow(new DataAccessResourceFailureException("jobs down"));
        when(repository.hrApplications(COMPANY_ID)).thenReturn(AnalyticsRepository.ApplicationAggregate.EMPTY);
        when(repository.hrInterviews(COMPANY_ID)).thenReturn(AnalyticsRepository.InterviewStats.EMPTY);
        when(repository.hrOffers(COMPANY_ID)).thenReturn(AnalyticsRepository.OfferStats.EMPTY);
        when(repository.hrInvitedApplications(COMPANY_ID)).thenReturn(0L);
        when(repository.hrApplicationTrend(COMPANY_ID, FROM, TODAY)).thenReturn(List.of());
        when(repository.hrApplicationTrend(COMPANY_ID, FROM_30, TODAY))
                .thenThrow(new DataAccessResourceFailureException("trend down"));
        when(repository.hrJobTrend(COMPANY_ID, FROM_30, TODAY)).thenReturn(List.of());
        when(repository.hrAvgOfferResponseDays(COMPANY_ID))
                .thenThrow(new DataAccessResourceFailureException("offers down"));
        when(aiInsightClient.forecast(eq("HR"), any())).thenReturn(forecastResponse());

        service.hrForecast(AUTH);

        ArgumentCaptor<Object> statsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(aiInsightClient).forecast(eq("HR"), statsCaptor.capture());
        Map<String, Object> stats = captureStats(statsCaptor.getValue());
        assertThat(stats.get("jobs")).isEqualTo(new JobStats(0, 0, 0, 0, 0));
        List<Map<String, Object>> recentApplications = (List<Map<String, Object>>) stats.get("recentApplications");
        assertThat(recentApplications).hasSize(30);
        assertThat(recentApplications).allMatch(p -> Long.valueOf(0L).equals(p.get("applications")));
        assertThat(stats.get("avgOfferResponseDays")).isNull();
    }

    @Test
    void hrForecast_aiFailurePropagates60003And50001() {
        when(companyClient.getCompanyId(AUTH)).thenReturn(null);
        when(aiInsightClient.forecast(eq("HR"), any()))
                .thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> service.hrForecast(AUTH))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(60003));

        when(aiInsightClient.forecast(eq("HR"), any()))
                .thenThrow(new BizException(CommonErrorCode.AI_TIMEOUT));
        assertThatThrownBy(() -> service.hrForecast(AUTH))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(50001));
    }

    @Test
    void adminForecast_forwardsPlatformStatsWithDashboardAnd30DayTrend() {
        when(repository.userRoleCounts()).thenReturn(Map.of("SEEKER", 5L, "HR", 2L, "ADMIN", 1L));
        when(repository.hubStatusCounts()).thenReturn(Map.of("DONE", 4L, "FAILED", 1L));
        when(repository.applicationTrend(FROM, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-21", 2)));
        when(repository.jobTrend(FROM, TODAY)).thenReturn(List.of());
        when(repository.applicationTrend(FROM_30, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-12-21", 2)));
        when(repository.jobTrend(FROM_30, TODAY)).thenReturn(List.of(
                new AnalyticsRepository.DailyCount("2026-11-22", 1)));
        ForecastResponse aiResponse = forecastResponse();
        when(aiInsightClient.forecast(eq("PLATFORM"), any())).thenReturn(aiResponse);

        ForecastResponse res = service.adminForecast();

        assertThat(res).isSameAs(aiResponse);
        ArgumentCaptor<Object> statsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(aiInsightClient).forecast(eq("PLATFORM"), statsCaptor.capture());
        Map<String, Object> stats = captureStats(statsCaptor.getValue());
        assertThat(stats.get("users")).isEqualTo(new AdminDashboardResponse.Users(5, 2, 1));
        assertThat(stats.get("hub")).isEqualTo(new AdminDashboardResponse.Hub(4, 1, 0, 0, 20.0));
        assertThat((List<?>) stats.get("trend")).hasSize(7);
        List<Map<String, Object>> recentApplications = (List<Map<String, Object>>) stats.get("recentApplications");
        assertThat(recentApplications).hasSize(30);
        assertThat(recentApplications.get(29)).containsEntry("date", "2026-12-21").containsEntry("applications", 2L);
        List<Map<String, Object>> recentJobs = (List<Map<String, Object>>) stats.get("recentJobs");
        assertThat(recentJobs).hasSize(30);
        assertThat(recentJobs.get(0)).containsEntry("date", "2026-11-22").containsEntry("jobs", 1L);
    }

    @Test
    void adminForecast_aiFailurePropagates60003() {
        when(aiInsightClient.forecast(eq("PLATFORM"), any()))
                .thenThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> service.adminForecast())
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }
}
