package com.zhipinyuntu.hub.consumer;

import com.zhipinyuntu.hub.service.MatchEvaluateProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * ApplicationSubmittedConsumer 单测：委托处理器；处理器异常被吞掉（不向外抛出，避免 Kafka 无限重投）。
 */
@ExtendWith(MockitoExtension.class)
class ApplicationSubmittedConsumerTest {

    @Mock
    private MatchEvaluateProcessor processor;

    @Test
    void onEvent_delegatesToProcessor() {
        ApplicationSubmittedConsumer consumer = new ApplicationSubmittedConsumer(processor);
        consumer.onEvent("{\"eventId\":\"e1\"}");
        verify(processor).handle("{\"eventId\":\"e1\"}");
    }

    @Test
    void onEvent_swallowsProcessorException() {
        ApplicationSubmittedConsumer consumer = new ApplicationSubmittedConsumer(processor);
        doThrow(new RuntimeException("boom")).when(processor).handle("bad");

        assertThatCode(() -> consumer.onEvent("bad")).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onEvent(null)).doesNotThrowAnyException();
    }
}
