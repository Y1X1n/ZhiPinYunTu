package com.zhipinyuntu.hub.consumer;

import com.zhipinyuntu.hub.service.TalentAiTaskProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.annotation.KafkaListener;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * 国金人才域 3 个薄 Kafka Consumer 单测：注解 topic / groupId 与契约 §5 一致，
 * 委托对应 {@link TalentAiTaskProcessor} 方法且吞掉处理器异常（不触发 Kafka 无限重投）。
 */
@ExtendWith(MockitoExtension.class)
class TalentConsumersTest {

    @Mock
    private TalentAiTaskProcessor processor;

    @Test
    void coachCompletedConsumer_subscribesExpectedTopicAndGroupAndDelegates() throws Exception {
        assertListener(TalentCoachCompletedConsumer.class, "zpy.talent.coach.completed");

        TalentCoachCompletedConsumer consumer = new TalentCoachCompletedConsumer(processor);
        consumer.onEvent("{\"eventId\":\"e-c1\"}");
        verify(processor).handleCoachCompleted("{\"eventId\":\"e-c1\"}");

        doThrow(new RuntimeException("boom")).when(processor).handleCoachCompleted("bad");
        assertThatCode(() -> consumer.onEvent("bad")).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onEvent(null)).doesNotThrowAnyException();
    }

    @Test
    void insightRequestedConsumer_subscribesExpectedTopicAndGroupAndDelegates() throws Exception {
        assertListener(TalentInsightRequestedConsumer.class, "zpy.talent.insight.requested");

        TalentInsightRequestedConsumer consumer = new TalentInsightRequestedConsumer(processor);
        consumer.onEvent("{\"eventId\":\"e-i1\"}");
        verify(processor).handleInventoryInsightRequested("{\"eventId\":\"e-i1\"}");

        doThrow(new RuntimeException("boom")).when(processor).handleInventoryInsightRequested("bad");
        assertThatCode(() -> consumer.onEvent("bad")).doesNotThrowAnyException();
    }

    @Test
    void devPlanRequestedConsumer_subscribesExpectedTopicAndGroupAndDelegates() throws Exception {
        assertListener(TalentDevPlanRequestedConsumer.class, "zpy.talent.devplan.requested");

        TalentDevPlanRequestedConsumer consumer = new TalentDevPlanRequestedConsumer(processor);
        consumer.onEvent("{\"eventId\":\"e-d1\"}");
        verify(processor).handleDevPlanRequested("{\"eventId\":\"e-d1\"}");

        doThrow(new RuntimeException("boom")).when(processor).handleDevPlanRequested("bad");
        assertThatCode(() -> consumer.onEvent("bad")).doesNotThrowAnyException();
    }

    @Test
    void allConsumers_areSpringComponentsWithSingleKafkaListenerMethod() {
        for (Class<?> clazz : Arrays.asList(TalentCoachCompletedConsumer.class,
                TalentInsightRequestedConsumer.class, TalentDevPlanRequestedConsumer.class)) {
            assertThat(clazz.getAnnotation(org.springframework.stereotype.Component.class)).isNotNull();
            long listenerCount = Arrays.stream(clazz.getDeclaredMethods())
                    .filter(m -> m.getAnnotation(KafkaListener.class) != null)
                    .count();
            assertThat(listenerCount).isEqualTo(1);
        }
    }

    private static void assertListener(Class<?> clazz, String expectedTopic) throws Exception {
        Method method = clazz.getMethod("onEvent", String.class);
        KafkaListener annotation = method.getAnnotation(KafkaListener.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.topics()).containsExactly(expectedTopic);
        assertThat(annotation.groupId()).isEqualTo("zpy-hub");
    }
}
