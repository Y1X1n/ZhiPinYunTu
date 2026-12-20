package com.zhipinyuntu.job.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * JobExpireScheduler 单测（M6_CONTRACTS §2）：@Scheduled cron 表达式契约（zpy.job.expire-cron 可覆盖）、
 * 调用 JobExpireService.expireJobs()、任务异常只记日志不向外抛出。
 */
@ExtendWith(MockitoExtension.class)
class JobExpireSchedulerTest {

    @Mock
    private JobExpireService jobExpireService;

    private JobExpireScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new JobExpireScheduler(jobExpireService);
    }

    @Test
    void expireJobs_hasScheduledAnnotationWithContractCron() throws NoSuchMethodException {
        Method method = JobExpireScheduler.class.getMethod("expireJobs");
        Scheduled scheduled = method.getAnnotation(Scheduled.class);

        assertThat(scheduled).isNotNull();
        assertThat(scheduled.cron()).isEqualTo("${zpy.job.expire-cron:0 */30 * * * *}");
    }

    @Test
    void expireJobs_callsExpireService() {
        when(jobExpireService.expireJobs())
                .thenReturn(new JobExpireService.ExpireResult(2, java.util.List.of(11L, 12L)));

        scheduler.expireJobs();

        verify(jobExpireService).expireJobs();
    }

    @Test
    void expireJobs_serviceFailure_isSwallowedAndLogged() {
        when(jobExpireService.expireJobs()).thenThrow(new RuntimeException("job db down"));

        assertThatCode(() -> scheduler.expireJobs()).doesNotThrowAnyException();
        verify(jobExpireService).expireJobs();
    }
}
