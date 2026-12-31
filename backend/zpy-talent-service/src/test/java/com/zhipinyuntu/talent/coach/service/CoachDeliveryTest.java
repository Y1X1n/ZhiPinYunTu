package com.zhipinyuntu.talent.coach.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.talent.coach.event.CoachEventPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.concurrent.CompletableFuture;

import static org.mockito.Mockito.*;

class CoachDeliveryTest {
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String,String> broker = mock(KafkaTemplate.class);
    private final CoachInternalService reports = mock(CoachInternalService.class);
    private final CoachEventPublisher events = new CoachEventPublisher(
            new EventPublisher(broker, new ObjectMapper().findAndRegisterModules()), reports);

    @Test
    void synchronousSendFailureIsReportedBeforeReturn() {
        when(broker.send(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("synthetic"));
        events.publishCompleted(1L,"current");
        verify(reports).deliveryFailed(1L,"current");
    }

    @Test
    void asynchronousErrorOnlyFailsItsOwnAttempt() {
        var receipt = new CompletableFuture<SendResult<String,String>>();
        when(broker.send(anyString(), anyString(), anyString())).thenReturn(receipt);
        events.publishCompleted(1L,"first");
        verifyNoInteractions(reports);
        receipt.completeExceptionally(new IllegalStateException("synthetic"));
        verify(reports,timeout(3000).times(1)).deliveryFailed(1L,"first");
    }

    @Test
    void acceptedMessageDoesNotCompleteOrFailTheReport() {
        when(broker.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        events.publishCompleted(1L,"accepted");
        verifyNoInteractions(reports);
    }
}
