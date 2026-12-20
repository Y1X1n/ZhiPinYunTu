package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.ApplyCountResponse;
import com.zhipinyuntu.job.dto.JobSnapshotResponse;
import com.zhipinyuntu.job.repository.JobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * JobInternalService 单测：内部职位快照（不分状态）与投递计数自增，不存在 40010。
 */
@ExtendWith(MockitoExtension.class)
class JobInternalServiceTest {

    private static final long JOB_ID = 1001L;

    @Mock
    private JobRepository jobRepository;

    private JobInternalService service;

    @BeforeEach
    void setUp() {
        service = new JobInternalService(jobRepository);
    }

    private static Job job(JobStatus status) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Job(JOB_ID, 42L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, status, null, null, null,
                10, 3, 1, now, now);
    }

    @Test
    void getSnapshot_anyStatus_returnsFullSnapshot() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.REVIEWING)));

        JobSnapshotResponse snapshot = service.getSnapshot(JOB_ID);

        assertThat(snapshot.id()).isEqualTo(JOB_ID);
        assertThat(snapshot.hrUserId()).isEqualTo(42L);
        assertThat(snapshot.companyName()).isEqualTo("某某科技");
        assertThat(snapshot.status()).isEqualTo("REVIEWING");
        assertThat(snapshot.description()).isEqualTo("负责后端开发");
    }

    @Test
    void getSnapshot_notFound_throws40010() {
        when(jobRepository.findById(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getSnapshot(JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void incrementApplyCount_success_returnsNewCount() {
        when(jobRepository.incrementApplyCount(JOB_ID)).thenReturn(Optional.of(4));

        ApplyCountResponse result = service.incrementApplyCount(JOB_ID);

        assertThat(result.id()).isEqualTo(JOB_ID);
        assertThat(result.applyCount()).isEqualTo(4);
    }

    @Test
    void incrementApplyCount_notFound_throws40010() {
        when(jobRepository.incrementApplyCount(JOB_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.incrementApplyCount(JOB_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }
}
