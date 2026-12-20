package com.zhipinyuntu.hub.consumer;

import com.zhipinyuntu.hub.service.InterviewEvaluateProcessor;
import com.zhipinyuntu.hub.service.InterviewQuestionsProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * M2 面试事件消费者单测：委托处理器；处理器异常被吞掉（不向外抛出，避免 Kafka 无限重投）。
 */
@ExtendWith(MockitoExtension.class)
class InterviewConsumersTest {

    @Mock
    private InterviewQuestionsProcessor questionsProcessor;
    @Mock
    private InterviewEvaluateProcessor evaluateProcessor;

    @Test
    void confirmedConsumer_delegatesAndSwallowsExceptions() {
        InterviewConfirmedConsumer consumer = new InterviewConfirmedConsumer(questionsProcessor);
        consumer.onEvent("{\"eventId\":\"e1\"}");
        verify(questionsProcessor).handle("{\"eventId\":\"e1\"}");

        doThrow(new RuntimeException("boom")).when(questionsProcessor).handle("bad");
        assertThatCode(() -> consumer.onEvent("bad")).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onEvent(null)).doesNotThrowAnyException();
    }

    @Test
    void completedConsumer_delegatesAndSwallowsExceptions() {
        InterviewCompletedConsumer consumer = new InterviewCompletedConsumer(evaluateProcessor);
        consumer.onEvent("{\"eventId\":\"e2\"}");
        verify(evaluateProcessor).handle("{\"eventId\":\"e2\"}");

        doThrow(new RuntimeException("boom")).when(evaluateProcessor).handle("bad");
        assertThatCode(() -> consumer.onEvent("bad")).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onEvent(null)).doesNotThrowAnyException();
    }
}
