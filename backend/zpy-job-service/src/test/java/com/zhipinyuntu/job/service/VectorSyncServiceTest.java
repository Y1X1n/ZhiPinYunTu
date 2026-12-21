package com.zhipinyuntu.job.service;

import com.zhipinyuntu.job.client.AiVectorClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * VectorSyncService 单测：removeAsync 在后台线程委托 {@link AiVectorClient#removeJob(long)}；
 * 客户端异常被吞掉且不阻塞后续任务；null 忽略。
 */
@ExtendWith(MockitoExtension.class)
class VectorSyncServiceTest {

    @Mock
    private AiVectorClient aiVectorClient;

    private VectorSyncService service;

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    @Test
    void removeAsync_delegatesToAiVectorClientAsynchronously() {
        service = new VectorSyncService(aiVectorClient);

        service.removeAsync(11L);

        verify(aiVectorClient, timeout(2000)).removeJob(11L);
    }

    @Test
    void removeAsync_clientThrows_exceptionSwallowedAndNextTaskStillRuns() {
        service = new VectorSyncService(aiVectorClient);
        doThrow(new IllegalStateException("vector down")).when(aiVectorClient).removeJob(11L);

        service.removeAsync(11L);
        service.removeAsync(12L);

        verify(aiVectorClient, timeout(2000)).removeJob(11L);
        verify(aiVectorClient, timeout(2000)).removeJob(12L);
    }

    @Test
    void removeAsync_nullJobId_isIgnored() {
        service = new VectorSyncService(aiVectorClient);

        service.removeAsync(null);

        verifyNoInteractions(aiVectorClient);
    }
}
