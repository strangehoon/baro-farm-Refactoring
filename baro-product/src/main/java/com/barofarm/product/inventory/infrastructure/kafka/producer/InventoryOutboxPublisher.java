package com.barofarm.product.inventory.infrastructure.kafka.producer;

import com.barofarm.product.inventory.domain.InventoryOutboxEvent;
import com.barofarm.product.inventory.domain.InventoryOutboxStatus;
import com.barofarm.product.inventory.infrastructure.InventoryOutboxEventJpaRepository;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class InventoryOutboxPublisher {

    private final InventoryOutboxEventJpaRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final Executor callbackExecutor;
    private CompletableFuture<Void> currentBatch = CompletableFuture.completedFuture(null);

    public InventoryOutboxPublisher(InventoryOutboxEventJpaRepository outboxRepository,
                                  KafkaTemplate<String, String> kafkaTemplate,
                                  @Qualifier("applicationTaskExecutor") Executor callbackExecutor) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.callbackExecutor = callbackExecutor;
    }

    @Scheduled(fixedDelay = 2000L)
    public synchronized void publishInventoryEvents() {
        if (!currentBatch.isDone()) {
            return;
        }
        List<InventoryOutboxEvent> events =
            outboxRepository.findTop100ByStatusOrderByCreatedAtAsc(InventoryOutboxStatus.PENDING);
        currentBatch = CompletableFuture.allOf(events.stream()
            .map(this::publish)
            .toArray(CompletableFuture<?>[]::new));
    }

    private CompletableFuture<Void> publish(InventoryOutboxEvent event) {
        try {
            return kafkaTemplate.send(event.getTopic(), event.getCorrelationId(), event.getPayload())
                .thenRunAsync(() -> {
                    event.markSent();
                    outboxRepository.save(event);
                }, callbackExecutor)
                .exceptionally(error -> {
                    log.error("Outbox send or update failed. id={}, topic={}", event.getId(), event.getTopic(), error);
                    return null;
                });
        } catch (RuntimeException error) {
            log.error("Outbox send failed. id={}, topic={}", event.getId(), event.getTopic(), error);
            return CompletableFuture.completedFuture(null);
        }
    }
}
