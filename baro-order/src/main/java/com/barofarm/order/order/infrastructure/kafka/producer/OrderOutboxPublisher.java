package com.barofarm.order.order.infrastructure.kafka.producer;

import com.barofarm.order.order.domain.OrderOutboxEvent;
import com.barofarm.order.order.domain.OrderOutboxStatus;
import com.barofarm.order.order.infrastructure.OrderOutboxEventJpaRepository;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class OrderOutboxPublisher {

    private final OrderOutboxEventJpaRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final Executor callbackExecutor;
    private CompletableFuture<Void> currentBatch = CompletableFuture.completedFuture(null);

    public OrderOutboxPublisher(OrderOutboxEventJpaRepository outboxRepository,
                                  @Qualifier("stringKafkaTemplate") KafkaTemplate<String, String> kafkaTemplate,
                                  @Qualifier("applicationTaskExecutor") Executor callbackExecutor) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.callbackExecutor = callbackExecutor;
    }

    @Scheduled(fixedDelay = 2000L)
    public synchronized void publishOrderEvents() {
        if (!currentBatch.isDone()) {
            return;
        }
        List<OrderOutboxEvent> events =
            outboxRepository.findTop100ByStatusOrderByCreatedAtAsc(OrderOutboxStatus.PENDING);
        currentBatch = CompletableFuture.allOf(events.stream()
            .map(this::publish)
            .toArray(CompletableFuture<?>[]::new));
    }

    private CompletableFuture<Void> publish(OrderOutboxEvent event) {
        CompletableFuture<SendResult<String, String>> acknowledgment;
        try {
            acknowledgment = kafkaTemplate.send(event.getTopic(), event.getCorrelationId(), event.getPayload());
        } catch (RuntimeException error) {
            acknowledgment = CompletableFuture.failedFuture(error);
        }
        return acknowledgment.<Void>handleAsync((result, error) -> {
            if (error == null) {
                event.markSent();
            } else {
                log.error("Outbox send failed. id={}, topic={}", event.getId(), event.getTopic(), error);
                event.recordFailure(error.toString());
            }
            outboxRepository.save(event);
            return null;
        }, callbackExecutor).exceptionally(error -> {
            log.error("Outbox update failed. id={}", event.getId(), error);
            return null;
        });
    }
}
