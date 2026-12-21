package com.zhipinyuntu.job.service;

import com.zhipinyuntu.job.cache.JobCache;
import com.zhipinyuntu.job.client.AiVectorClient;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.repository.JobRepository;
import com.zhipinyuntu.job.search.JobSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * JobExpireService 单测（M6_CONTRACTS §2）：过期扫描返回 {expired, jobIds}、
 * 逐个清理 Redis 详情缓存与 ES 文档、无过期职位时不触发清理、仓库异常向上抛出。
 */
@ExtendWith(MockitoExtension.class)
class JobExpireServiceTest {

    @Mock
    private JobRepository jobRepository;
    @Mock
    private JobSearchService jobSearchService;
    @Mock
    private JobCache jobCache;
    @Mock
    private ChannelDispatchService channelDispatchService;
    @Mock
    private AiVectorClient aiVectorClient;

    private JobExpireService service;

    @BeforeEach
    void setUp() {
        service = new JobExpireService(jobRepository, jobSearchService, jobCache,
                channelDispatchService, aiVectorClient);
    }

    @Test
    void expireJobs_noOverdueJobs_returnsZeroWithoutCleanup() {
        when(jobRepository.expireOverdueJobs()).thenReturn(List.of());

        JobExpireService.ExpireResult result = service.expireJobs();

        assertThat(result.expired()).isZero();
        assertThat(result.jobIds()).isEmpty();
        verify(jobRepository).expireOverdueJobs();
        verifyNoInteractions(jobCache, jobSearchService);
    }

    @Test
    void expireJobs_overdueJobs_evictsCacheAndDeletesEsDocsForEachJob() {
        when(jobRepository.expireOverdueJobs()).thenReturn(List.of(11L, 12L, 13L));

        JobExpireService.ExpireResult result = service.expireJobs();

        assertThat(result.expired()).isEqualTo(3);
        assertThat(result.jobIds()).containsExactly(11L, 12L, 13L);
        for (long jobId : new long[]{11L, 12L, 13L}) {
            InOrder order = inOrder(jobCache, jobSearchService);
            order.verify(jobCache).evict(jobId);
            order.verify(jobSearchService).delete(jobId);
        }
    }

    @Test
    void expireJobs_repositoryFailure_propagatesException() {
        when(jobRepository.expireOverdueJobs()).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.expireJobs()).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(jobCache, jobSearchService);
    }

    @Test
    void expireJobs_overdueJobs_dispatchesOfflineAndRemovesVectors() {
        when(jobRepository.expireOverdueJobs()).thenReturn(List.of(11L, 12L));
        Job expired11 = expiredJob(11L);
        Job expired12 = expiredJob(12L);
        when(jobRepository.findByIds(List.of(11L, 12L))).thenReturn(List.of(expired11, expired12));

        JobExpireService.ExpireResult result = service.expireJobs();

        assertThat(result.expired()).isEqualTo(2);
        verify(aiVectorClient).removeJob(11L);
        verify(aiVectorClient).removeJob(12L);
        verify(channelDispatchService).dispatchOffline(expired11);
        verify(channelDispatchService).dispatchOffline(expired12);
    }

    @Test
    void expireJobs_noOverdueJobs_doesNotTouchVectorOrChannels() {
        when(jobRepository.expireOverdueJobs()).thenReturn(List.of());

        service.expireJobs();

        verify(aiVectorClient, never()).removeJob(anyLong());
        verifyNoInteractions(channelDispatchService);
    }

    @Test
    void expireJobs_snapshotMissing_stillRemovesVectorWithoutDispatch() {
        when(jobRepository.expireOverdueJobs()).thenReturn(List.of(11L));
        when(jobRepository.findByIds(List.of(11L))).thenReturn(List.of());

        service.expireJobs();

        verify(jobCache).evict(11L);
        verify(jobSearchService).delete(11L);
        verify(aiVectorClient).removeJob(11L);
        verifyNoInteractions(channelDispatchService);
    }

    private static Job expiredJob(long id) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Job(id, 42L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, JobStatus.EXPIRED, null, null,
                null, 10, 3, 1, now, now);
    }
}
