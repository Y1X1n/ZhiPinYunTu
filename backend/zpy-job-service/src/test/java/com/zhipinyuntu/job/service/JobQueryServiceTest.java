package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiVectorClient;
import com.zhipinyuntu.job.client.ResumeClient;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.JobCard;
import com.zhipinyuntu.job.dto.JobPublicDetailResponse;
import com.zhipinyuntu.job.dto.RecommendResponse;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.search.JobSearchQuery;
import com.zhipinyuntu.job.search.JobSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * JobQueryService 单测：搜索（ES 优先 / ES 不可用回退 PG / 分页归一）、详情（Redis 缓存命中与回源、
 * 仅 PUBLISHED 可见 40002/40010、浏览数 +1）、推荐（无简历 LATEST、意向匹配 INTENT_MATCH + 不足补最新、
 * resume 不可用降级 LATEST、ES 不可用回退 PG）。
 */
@ExtendWith(MockitoExtension.class)
class JobQueryServiceTest {

    private static final long JOB_ID = 1001L;
    private static final String AUTH = "Bearer seeker-token";

    @Mock
    private JobRepository jobRepository;
    @Mock
    private JobSearchService jobSearchService;
    @Mock
    private JobCache jobCache;
    @Mock
    private ResumeClient resumeClient;
    @Mock
    private AiVectorClient aiVectorClient;

    private JobQueryService service;

    @BeforeEach
    void setUp() {
        service = new JobQueryService(jobRepository, jobSearchService, jobCache, resumeClient, aiVectorClient);
    }

    private static Job job(JobStatus status, int viewCount) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 20, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Job(JOB_ID, 42L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, status, null, null, null,
                viewCount, 3, 1, now, now);
    }

    private static JobCard card(long id, String title) {
        return new JobCard(id, title, 7L, "某某科技", "上海", "技术", "FULL_TIME", 15000, 25000, false,
                "3-5年", "本科", OffsetDateTime.of(2026, 12, 20, 10, 0, 0, 0, OffsetDateTime.now().getOffset()));
    }

    // ------------------------------------------------------------------ search

    @Test
    void search_esHit_returnsEsResultWithoutPgFallback() {
        JobCard c = card(JOB_ID, "Java后端开发工程师");
        when(jobSearchService.search(any(JobSearchQuery.class)))
                .thenReturn(Optional.of(new JobSearchService.SearchPage(1L, List.of(c))));

        PageResult<JobCard> result = service.search("Java", "上海", "技术", "FULL_TIME", 15000, 30000,
                "3-5年", "本科", "relevance", 1, 10);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items()).containsExactly(c);
        verifyNoInteractions(jobRepository, jobCache, resumeClient);
    }

    @Test
    void search_esUnavailable_fallsBackToPgWithClampedPaging() {
        JobCard c = card(JOB_ID, "Java后端开发工程师");
        when(jobSearchService.search(any(JobSearchQuery.class))).thenReturn(Optional.empty());
        when(jobRepository.countPublishedFallback(any(JobSearchQuery.class))).thenReturn(1L);
        when(jobRepository.listPublishedFallback(any(JobSearchQuery.class), eq(100), eq(100L)))
                .thenReturn(List.of(c));

        PageResult<JobCard> result = service.search("  Java ", null, null, null, null, null, null, null,
                "unknown-sort", 2, 500);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).containsExactly(c);

        ArgumentCaptor<JobSearchQuery> captor = ArgumentCaptor.forClass(JobSearchQuery.class);
        verify(jobSearchService).search(captor.capture());
        JobSearchQuery q = captor.getValue();
        assertThat(q.keyword()).isEqualTo("Java");
        assertThat(q.sort()).isEqualTo("latest");
        assertThat(q.page()).isEqualTo(2);
        assertThat(q.pageSize()).isEqualTo(100);
        verify(jobRepository).countPublishedFallback(q);
    }

    @Test
    void search_esUnavailable_zeroTotal_skipsListQuery() {
        when(jobSearchService.search(any())).thenReturn(Optional.empty());
        when(jobRepository.countPublishedFallback(any())).thenReturn(0L);

        PageResult<JobCard> result = service.search(null, null, null, null, null, null, null, null, null, 1, 10);

        assertThat(result.items()).isEmpty();
        verify(jobRepository, never()).listPublishedFallback(any(), anyInt(), anyLong());
    }

    // ------------------------------------------------------------------ detail

    @Test
    void getPublicDetail_cacheMiss_published_readsDbIncrementsViewsAndCaches() {
        when(jobCache.get(JOB_ID)).thenReturn(Optional.empty());
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED, 10)));
        when(jobRepository.incrementViewCount(JOB_ID)).thenReturn(Optional.of(11));

        JobPublicDetailResponse result = service.getPublicDetail(JOB_ID);

        assertThat(result.id()).isEqualTo(JOB_ID);
        assertThat(result.status()).isEqualTo("PUBLISHED");
        assertThat(result.viewCount()).isEqualTo(11);
        verify(jobCache).put(eq(JOB_ID), any(JobPublicDetailResponse.class));
    }

    @Test
    void getPublicDetail_cacheHit_incrementsViewCountAndRefreshesCache() {
        JobPublicDetailResponse cached = JobPublicDetailResponse.from(job(JobStatus.PUBLISHED, 11), 11);
        when(jobCache.get(JOB_ID)).thenReturn(Optional.of(cached));
        when(jobRepository.incrementViewCount(JOB_ID)).thenReturn(Optional.of(12));

        JobPublicDetailResponse result = service.getPublicDetail(JOB_ID);

        assertThat(result.viewCount()).isEqualTo(12);
        assertThat(result.title()).isEqualTo("Java后端开发工程师");
        verify(jobRepository, never()).findById(anyLong());
        verify(jobCache).put(JOB_ID, result);
    }

    @Test
    void getPublicDetail_cacheHitButStaleNonPublished_evictsAndFallsBackToDb() {
        JobPublicDetailResponse stale = JobPublicDetailResponse.from(job(JobStatus.PAUSED, 12), 12);
        when(jobCache.get(JOB_ID)).thenReturn(Optional.of(stale));
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED, 12)));

        assertThatThrownBy(() -> service.getPublicDetail(JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40002));
        verify(jobCache).evict(JOB_ID);
        verify(jobRepository, never()).incrementViewCount(anyLong());
    }

    @Test
    void getPublicDetail_notPublished_throws40002() {
        when(jobCache.get(JOB_ID)).thenReturn(Optional.empty());
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PAUSED, 3)));

        assertThatThrownBy(() -> service.getPublicDetail(JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40002));
        verify(jobRepository, never()).incrementViewCount(anyLong());
        verify(jobCache, never()).put(anyLong(), any());
    }

    @Test
    void getPublicDetail_notFound_throws40010() {
        when(jobCache.get(JOB_ID)).thenReturn(Optional.empty());
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getPublicDetail(JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    // ------------------------------------------------------------------ recommend

    @Test
    void recommend_noResume_returnsLatestViaEs() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.empty());
        List<JobCard> latest = List.of(card(2L, "最新职位A"), card(1L, "最新职位B"));
        when(jobSearchService.search(any(JobSearchQuery.class)))
                .thenReturn(Optional.of(new JobSearchService.SearchPage(2L, latest)));

        RecommendResponse result = service.recommend(AUTH, 10);

        assertThat(result.strategy()).isEqualTo("LATEST");
        assertThat(result.items()).containsExactlyElementsOf(latest);
        ArgumentCaptor<JobSearchQuery> captor = ArgumentCaptor.forClass(JobSearchQuery.class);
        verify(jobSearchService).search(captor.capture());
        assertThat(captor.getValue().sort()).isEqualTo("latest");
        assertThat(captor.getValue().keyword()).isNull();
        verify(jobRepository, never()).listPublishedLatest(anyInt());
    }

    @Test
    void recommend_noResumeAndEsDown_fallsBackToPgLatest() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.empty());
        when(jobSearchService.search(any())).thenReturn(Optional.empty());
        List<JobCard> latest = List.of(card(2L, "最新职位A"));
        when(jobRepository.listPublishedLatest(10)).thenReturn(latest);

        RecommendResponse result = service.recommend(AUTH, 10);

        assertThat(result.strategy()).isEqualTo("LATEST");
        assertThat(result.items()).containsExactlyElementsOf(latest);
    }

    @Test
    void recommend_resumeIntent_hitsLessThanLimit_fillsWithLatestExcludingDuplicates() {
        ResumeClient.ResumeIntent intent = new ResumeClient.ResumeIntent("上海", "Java开发",
                List.of("Java", "Spring Boot"));
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(intent));
        JobCard matched = card(100L, "Java后端开发工程师");
        when(jobSearchService.recommend("上海", "Java开发 Java Spring Boot", 3))
                .thenReturn(Optional.of(List.of(matched)));
        // 补位最新：返回 matched（重复）+ 两个新职位
        JobCard latest1 = card(200L, "最新职位A");
        JobCard latest2 = card(201L, "最新职位B");
        when(jobSearchService.search(any(JobSearchQuery.class)))
                .thenReturn(Optional.of(new JobSearchService.SearchPage(3L, List.of(matched, latest1, latest2))));

        RecommendResponse result = service.recommend(AUTH, 3);

        assertThat(result.strategy()).isEqualTo("INTENT_MATCH");
        assertThat(result.items()).extracting(JobCard::id).containsExactly(100L, 200L, 201L);
    }

    @Test
    void recommend_resumeIntent_fullHits_doesNotFill() {
        ResumeClient.ResumeIntent intent = new ResumeClient.ResumeIntent("上海", "Java开发", List.of());
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(intent));
        JobCard matched = card(100L, "Java后端开发工程师");
        when(jobSearchService.recommend("上海", "Java开发", 1)).thenReturn(Optional.of(List.of(matched)));

        RecommendResponse result = service.recommend(AUTH, 1);

        assertThat(result.strategy()).isEqualTo("INTENT_MATCH");
        assertThat(result.items()).containsExactly(matched);
        verify(jobSearchService, never()).search(any());
    }

    @Test
    void recommend_resumeIntent_noHits_fallsBackToLatest() {
        ResumeClient.ResumeIntent intent = new ResumeClient.ResumeIntent("上海", "Java开发", List.of());
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(intent));
        when(jobSearchService.recommend("上海", "Java开发", 10)).thenReturn(Optional.of(List.of()));
        List<JobCard> latest = List.of(card(2L, "最新职位A"));
        when(jobSearchService.search(any())).thenReturn(Optional.of(new JobSearchService.SearchPage(1L, latest)));

        RecommendResponse result = service.recommend(AUTH, 10);

        assertThat(result.strategy()).isEqualTo("LATEST");
        assertThat(result.items()).containsExactlyElementsOf(latest);
    }

    @Test
    void recommend_intentEsDown_fallsBackToPgLatest() {
        ResumeClient.ResumeIntent intent = new ResumeClient.ResumeIntent("上海", "Java开发", List.of());
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(intent));
        when(jobSearchService.recommend("上海", "Java开发", 10)).thenReturn(Optional.empty());
        when(jobSearchService.search(any())).thenReturn(Optional.empty());
        List<JobCard> latest = List.of(card(2L, "最新职位A"));
        when(jobRepository.listPublishedLatest(10)).thenReturn(latest);

        RecommendResponse result = service.recommend(AUTH, 10);

        assertThat(result.strategy()).isEqualTo("LATEST");
        assertThat(result.items()).containsExactlyElementsOf(latest);
    }

    @Test
    void recommend_resumeClientUnavailable_degradesToLatest() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.empty());
        when(jobSearchService.search(any())).thenReturn(Optional.empty());
        when(jobRepository.listPublishedLatest(10)).thenReturn(List.of(card(2L, "最新职位A")));

        RecommendResponse result = service.recommend(AUTH, 10);

        assertThat(result.strategy()).isEqualTo("LATEST");
        assertThat(result.items()).hasSize(1);
    }

    @Test
    void recommend_limitNormalized_defaultWhenNonPositive() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.empty());
        when(jobSearchService.search(any())).thenReturn(Optional.empty());
        when(jobRepository.listPublishedLatest(10)).thenReturn(List.of());

        RecommendResponse result = service.recommend(AUTH, -5);

        assertThat(result.strategy()).isEqualTo("LATEST");
        verify(jobRepository).listPublishedLatest(10);
    }

    @Test
    void buildIntentText_joinsCategoryAndSkills() {
        assertThat(JobQueryService.buildIntentText(new ResumeClient.ResumeIntent("上海", "Java开发",
                List.of("Java", " Spring Boot ")))).isEqualTo("Java开发 Java Spring Boot");
        assertThat(JobQueryService.buildIntentText(new ResumeClient.ResumeIntent(null, null, List.of())))
                .isNull();
        assertThat(JobQueryService.buildIntentText(new ResumeClient.ResumeIntent(null, null, List.of("Redis"))))
                .isEqualTo("Redis");
    }

    // ------------------------------------------------------------------ M8 向量混合召回

    private static ResumeClient.ResumeIntent vectorIntent() {
        return new ResumeClient.ResumeIntent("上海", "Java开发", List.of("Java", "Spring Boot"),
                "resume-1", "技能：Java、Spring Boot\n求职意向：Java开发 上海");
    }

    @Test
    void recommend_vectorHits_orderedFirstThenEsMatchedDeduped() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(vectorIntent()));
        JobCard vector1 = card(501L, "向量命中A");
        JobCard vector2 = card(502L, "向量命中B");
        when(aiVectorClient.recommendJobs("resume-1", "技能：Java、Spring Boot\n求职意向：Java开发 上海", "上海", 6))
                .thenReturn(List.of(501L, 502L));
        when(jobRepository.listPublishedByIds(List.of(501L, 502L))).thenReturn(List.of(vector1, vector2));
        JobCard esHit = card(100L, "ES 意向命中");
        when(jobSearchService.recommend("上海", "Java开发 Java Spring Boot", 3))
                .thenReturn(Optional.of(List.of(vector1, esHit)));

        RecommendResponse result = service.recommend(AUTH, 3);

        assertThat(result.strategy()).isEqualTo("VECTOR_MATCH");
        assertThat(result.items()).extracting(JobCard::id).containsExactly(501L, 502L, 100L);
        verify(jobSearchService).recommend("上海", "Java开发 Java Spring Boot", 3);
        verify(jobSearchService, never()).search(any());
    }

    @Test
    void recommend_vectorHitsExceedLimit_returnsVectorOrderTrimmed() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(vectorIntent()));
        JobCard vector1 = card(501L, "向量命中A");
        JobCard vector2 = card(502L, "向量命中B");
        JobCard vector3 = card(503L, "向量命中C");
        when(aiVectorClient.recommendJobs("resume-1", "技能：Java、Spring Boot\n求职意向：Java开发 上海", "上海", 4))
                .thenReturn(List.of(501L, 502L, 503L));
        when(jobRepository.listPublishedByIds(List.of(501L, 502L, 503L)))
                .thenReturn(List.of(vector1, vector2, vector3));
        when(jobSearchService.recommend("上海", "Java开发 Java Spring Boot", 2))
                .thenReturn(Optional.of(List.of(vector1)));
        RecommendResponse result = service.recommend(AUTH, 2);

        assertThat(result.strategy()).isEqualTo("VECTOR_MATCH");
        assertThat(result.items()).extracting(JobCard::id).containsExactly(501L, 502L);
        verify(jobSearchService, never()).search(any());
    }

    @Test
    void recommend_vectorHitsButEsEmpty_fillsWithLatestKeepingVectorStrategy() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(vectorIntent()));
        JobCard vector1 = card(501L, "向量命中A");
        when(aiVectorClient.recommendJobs(any(), any(), eq("上海"), anyInt())).thenReturn(List.of(501L));
        when(jobRepository.listPublishedByIds(List.of(501L))).thenReturn(List.of(vector1));
        when(jobSearchService.recommend("上海", "Java开发 Java Spring Boot", 2)).thenReturn(Optional.of(List.of()));
        JobCard latest = card(503L, "最新补位");
        when(jobSearchService.search(any(JobSearchQuery.class)))
                .thenReturn(Optional.of(new JobSearchService.SearchPage(2L, List.of(vector1, latest))));

        RecommendResponse result = service.recommend(AUTH, 2);

        assertThat(result.strategy()).isEqualTo("VECTOR_MATCH");
        assertThat(result.items()).extracting(JobCard::id).containsExactly(501L, 503L);
    }

    @Test
    void recommend_vectorUnavailable_degradesToIntentMatch() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(vectorIntent()));
        when(aiVectorClient.recommendJobs(any(), any(), any(), anyInt())).thenReturn(List.of());
        JobCard esHit = card(100L, "ES 意向命中");
        when(jobSearchService.recommend("上海", "Java开发 Java Spring Boot", 1))
                .thenReturn(Optional.of(List.of(esHit)));

        RecommendResponse result = service.recommend(AUTH, 1);

        assertThat(result.strategy()).isEqualTo("INTENT_MATCH");
        assertThat(result.items()).containsExactly(esHit);
        verify(jobRepository, never()).listPublishedByIds(any());
    }

    @Test
    void recommend_vectorThrows_degradesToLatestWithoutBreaking() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(vectorIntent()));
        when(aiVectorClient.recommendJobs(any(), any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("vector down"));
        when(jobSearchService.recommend(any(), any(), anyInt())).thenReturn(Optional.of(List.of()));
        List<JobCard> latest = List.of(card(2L, "最新职位A"));
        when(jobSearchService.search(any())).thenReturn(Optional.of(new JobSearchService.SearchPage(1L, latest)));

        RecommendResponse result = service.recommend(AUTH, 10);

        assertThat(result.strategy()).isEqualTo("LATEST");
        assertThat(result.items()).containsExactlyElementsOf(latest);
    }

    @Test
    void recommend_vectorIdsAllUnpublished_degradesToIntentMatch() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(vectorIntent()));
        when(aiVectorClient.recommendJobs(any(), any(), eq("上海"), anyInt())).thenReturn(List.of(999L));
        when(jobRepository.listPublishedByIds(List.of(999L))).thenReturn(List.of());
        JobCard esHit = card(100L, "ES 意向命中");
        when(jobSearchService.recommend("上海", "Java开发 Java Spring Boot", 1))
                .thenReturn(Optional.of(List.of(esHit)));

        RecommendResponse result = service.recommend(AUTH, 1);

        assertThat(result.strategy()).isEqualTo("INTENT_MATCH");
        assertThat(result.items()).containsExactly(esHit);
    }

    @Test
    void recommend_legacyIntentWithoutVectorFields_skipsVectorCall() {
        ResumeClient.ResumeIntent legacy = new ResumeClient.ResumeIntent("上海", "Java开发", List.of("Java"));
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(legacy));
        JobCard matched = card(100L, "Java后端开发工程师");
        when(jobSearchService.recommend("上海", "Java开发 Java", 1)).thenReturn(Optional.of(List.of(matched)));

        RecommendResponse result = service.recommend(AUTH, 1);

        assertThat(result.strategy()).isEqualTo("INTENT_MATCH");
        verifyNoInteractions(aiVectorClient);
    }

    @Test
    void recommend_profileOnlyIntent_skipsEsIntentSearchAndFallsBackToLatestWhenNoVectorHits() {
        ResumeClient.ResumeIntent profileOnly = new ResumeClient.ResumeIntent(null, null, List.of(),
                "resume-1", "自我评价：热爱后端开发");
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(profileOnly));
        when(aiVectorClient.recommendJobs("resume-1", "自我评价：热爱后端开发", null, 6)).thenReturn(List.of());
        List<JobCard> latest = List.of(card(2L, "最新职位A"));
        when(jobSearchService.search(any(JobSearchQuery.class)))
                .thenReturn(Optional.of(new JobSearchService.SearchPage(1L, latest)));

        RecommendResponse result = service.recommend(AUTH, 3);

        assertThat(result.strategy()).isEqualTo("LATEST");
        assertThat(result.items()).containsExactlyElementsOf(latest);
        verify(jobSearchService, never()).recommend(any(), any(), anyInt());
    }

    @Test
    void recommend_profileOnlyIntent_vectorHitsStillReturned() {
        ResumeClient.ResumeIntent profileOnly = new ResumeClient.ResumeIntent(null, null, List.of(),
                "resume-1", "自我评价：热爱后端开发");
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(profileOnly));
        JobCard vector1 = card(501L, "向量命中A");
        when(aiVectorClient.recommendJobs("resume-1", "自我评价：热爱后端开发", null, 4)).thenReturn(List.of(501L));
        when(jobRepository.listPublishedByIds(List.of(501L))).thenReturn(List.of(vector1));
        JobCard latest = card(503L, "最新补位");
        when(jobSearchService.search(any(JobSearchQuery.class)))
                .thenReturn(Optional.of(new JobSearchService.SearchPage(2L, List.of(vector1, latest))));

        RecommendResponse result = service.recommend(AUTH, 2);

        assertThat(result.strategy()).isEqualTo("VECTOR_MATCH");
        assertThat(result.items()).extracting(JobCard::id).containsExactly(501L, 503L);
        verify(jobSearchService, never()).recommend(any(), any(), anyInt());
    }

    @Test
    void recommend_vectorTopK_cappedAt30AndDoubledLimit() {
        when(resumeClient.fetchDefaultResumeIntent(AUTH)).thenReturn(Optional.of(vectorIntent()));
        when(aiVectorClient.recommendJobs(any(), any(), any(), anyInt())).thenReturn(List.of());
        when(jobSearchService.recommend(any(), any(), anyInt())).thenReturn(Optional.of(List.of()));
        when(jobSearchService.search(any())).thenReturn(Optional.of(new JobSearchService.SearchPage(0L, List.of())));

        service.recommend(AUTH, 50);

        verify(aiVectorClient).recommendJobs("resume-1", "技能：Java、Spring Boot\n求职意向：Java开发 上海", "上海", 30);
    }
}
