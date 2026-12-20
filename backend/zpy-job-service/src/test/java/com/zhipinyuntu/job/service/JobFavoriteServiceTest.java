package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.FavoriteJobItem;
import com.zhipinyuntu.job.dto.FavoriteResponse;
import com.zhipinyuntu.job.repository.FavoriteRepository;
import com.zhipinyuntu.job.repository.JobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * JobFavoriteService 单测（M4_CONTRACTS §1）：收藏成功 / 重复收藏幂等 / 职位不存在 40010 /
 * 非 PUBLISHED 40002 / 取消收藏幂等 / 我的收藏分页归一与字段映射。
 */
@ExtendWith(MockitoExtension.class)
class JobFavoriteServiceTest {

    private static final long USER_ID = 42L;
    private static final long JOB_ID = 1001L;

    @Mock
    private FavoriteRepository favoriteRepository;
    @Mock
    private JobRepository jobRepository;

    private JobFavoriteService service;

    @BeforeEach
    void setUp() {
        service = new JobFavoriteService(favoriteRepository, jobRepository);
    }

    private static Job job(JobStatus status) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 21, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        return new Job(JOB_ID, 17L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, status, null, null, null,
                10, 3, 1, now, now);
    }

    // ------------------------------------------------------------------ favorite

    @Test
    void favorite_publishedJob_insertsAndReturnsFavoritedTrue() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(favoriteRepository.insertIgnore(USER_ID, JOB_ID)).thenReturn(1);

        FavoriteResponse result = service.favorite(USER_ID, JOB_ID);

        assertThat(result.jobId()).isEqualTo(JOB_ID);
        assertThat(result.favorited()).isTrue();
        verify(favoriteRepository).insertIgnore(USER_ID, JOB_ID);
    }

    @Test
    void favorite_alreadyFavorited_idempotentReturnsTrue() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.PUBLISHED)));
        when(favoriteRepository.insertIgnore(USER_ID, JOB_ID)).thenReturn(0);

        FavoriteResponse result = service.favorite(USER_ID, JOB_ID);

        assertThat(result.jobId()).isEqualTo(JOB_ID);
        assertThat(result.favorited()).isTrue();
        verify(favoriteRepository).insertIgnore(USER_ID, JOB_ID);
    }

    @Test
    void favorite_jobNotFound_throws40010() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.favorite(USER_ID, JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
        verifyNoInteractions(favoriteRepository);
    }

    @Test
    void favorite_nonPublishedStatus_throws40002() {
        for (JobStatus status : List.of(JobStatus.DRAFT, JobStatus.REVIEWING, JobStatus.REJECTED,
                JobStatus.PAUSED, JobStatus.OFFLINE, JobStatus.EXPIRED)) {
            when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(status)));

            assertThatThrownBy(() -> service.favorite(USER_ID, JOB_ID))
                    .isInstanceOfSatisfying(BizException.class,
                            ex -> assertThat(ex.getCode()).isEqualTo(40002));
        }
        verify(favoriteRepository, never()).insertIgnore(anyLong(), anyLong());
    }

    // ------------------------------------------------------------------ unfavorite

    @Test
    void unfavorite_existingFavorite_deletesAndReturnsFavoritedFalse() {
        when(favoriteRepository.delete(USER_ID, JOB_ID)).thenReturn(1);

        FavoriteResponse result = service.unfavorite(USER_ID, JOB_ID);

        assertThat(result.jobId()).isEqualTo(JOB_ID);
        assertThat(result.favorited()).isFalse();
        verify(favoriteRepository).delete(USER_ID, JOB_ID);
        verifyNoInteractions(jobRepository);
    }

    @Test
    void unfavorite_notFavoritedOrJobMissing_idempotentReturnsFalse() {
        when(favoriteRepository.delete(USER_ID, JOB_ID)).thenReturn(0);

        FavoriteResponse result = service.unfavorite(USER_ID, JOB_ID);

        assertThat(result.jobId()).isEqualTo(JOB_ID);
        assertThat(result.favorited()).isFalse();
        verify(favoriteRepository).delete(USER_ID, JOB_ID);
        verifyNoInteractions(jobRepository);
    }

    // ------------------------------------------------------------------ listMine

    @Test
    void listMine_mapsAllFieldsIncludingOfflineStatusAndClampsPaging() {
        OffsetDateTime favoritedAt = OffsetDateTime.of(2026, 12, 21, 12, 30, 0, 0,
                OffsetDateTime.now().getOffset());
        FavoriteJobItem item = new FavoriteJobItem(JOB_ID, "Java后端开发工程师", 7L, "某某科技", "上海",
                "技术", "FULL_TIME", 15000, 25000, false, "3-5年", "本科", "OFFLINE", favoritedAt);
        when(favoriteRepository.countByUser(USER_ID)).thenReturn(1L);
        when(favoriteRepository.listByUser(USER_ID, 100, 0L)).thenReturn(List.of(item));

        PageResult<FavoriteJobItem> result = service.listMine(USER_ID, 0, 500);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        assertThat(result.items()).hasSize(1);
        FavoriteJobItem view = result.items().get(0);
        assertThat(view.id()).isEqualTo(JOB_ID);
        assertThat(view.title()).isEqualTo("Java后端开发工程师");
        assertThat(view.companyId()).isEqualTo(7L);
        assertThat(view.companyName()).isEqualTo("某某科技");
        assertThat(view.city()).isEqualTo("上海");
        assertThat(view.category()).isEqualTo("技术");
        assertThat(view.workType()).isEqualTo("FULL_TIME");
        assertThat(view.salaryMin()).isEqualTo(15000);
        assertThat(view.salaryMax()).isEqualTo(25000);
        assertThat(view.salaryNegotiable()).isFalse();
        assertThat(view.experience()).isEqualTo("3-5年");
        assertThat(view.education()).isEqualTo("本科");
        assertThat(view.status()).isEqualTo("OFFLINE");
        assertThat(view.favoritedAt()).isEqualTo(favoritedAt);
        verify(favoriteRepository).countByUser(USER_ID);
        verify(favoriteRepository).listByUser(USER_ID, 100, 0L);
    }

    @Test
    void listMine_secondPage_computesOffset() {
        FavoriteJobItem item = new FavoriteJobItem(JOB_ID, "Java后端开发工程师", 7L, "某某科技", "上海",
                "技术", "FULL_TIME", 15000, 25000, false, "3-5年", "本科", "PUBLISHED", OffsetDateTime.now());
        when(favoriteRepository.countByUser(USER_ID)).thenReturn(7L);
        when(favoriteRepository.listByUser(USER_ID, 5, 5L)).thenReturn(List.of(item));

        PageResult<FavoriteJobItem> result = service.listMine(USER_ID, 2, 5);

        assertThat(result.total()).isEqualTo(7);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.pageSize()).isEqualTo(5);
        assertThat(result.items()).hasSize(1);
        verify(favoriteRepository).countByUser(USER_ID);
        verify(favoriteRepository).listByUser(USER_ID, 5, 5L);
    }

    @Test
    void listMine_invalidPageSize_defaultsTo10() {
        when(favoriteRepository.countByUser(USER_ID)).thenReturn(0L);

        PageResult<FavoriteJobItem> result = service.listMine(USER_ID, 1, 0);

        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
        verify(favoriteRepository, never()).listByUser(anyLong(), anyInt(), anyLong());
    }

    @Test
    void listMine_emptyTotal_skipsListQuery() {
        when(favoriteRepository.countByUser(USER_ID)).thenReturn(0L);

        PageResult<FavoriteJobItem> result = service.listMine(USER_ID, 3, 10);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(3);
        assertThat(result.pageSize()).isEqualTo(10);
        assertThat(result.items()).isEmpty();
        verify(favoriteRepository).countByUser(USER_ID);
        verify(favoriteRepository, never()).listByUser(anyLong(), anyInt(), anyLong());
    }
}
