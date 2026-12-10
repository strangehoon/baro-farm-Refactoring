package com.barofarm.product.inventory.infrastructure.kafka.producer;

import com.barofarm.product.inventory.domain.InventoryOutboxEvent;
import com.barofarm.product.inventory.domain.InventoryOutboxStatus;
import com.barofarm.product.inventory.infrastructure.InventoryOutboxEventJpaRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class InventoryOutboxPublisher {

    private final InventoryOutboxEventJpaRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Scheduled(fixedDelay = 2000L)
    public void publishInventoryEvents() {
        List<InventoryOutboxEvent> events =
            outboxRepository.findTop100ByStatusOrderByCreatedAtAsc(InventoryOutboxStatus.PENDING);
        for (InventoryOutboxEvent event : events) {
            try {
                kafkaTemplate.send(event.getTopic(), event.getCorrelationId(), event.getPayload()).join();
                event.markSent();
            } catch (RuntimeException e) {
                log.error("Outbox send failed. id={}, topic={}", event.getId(), event.getTopic(), e);
                continue;
            }
            try {
                outboxRepository.save(event);
            } catch (RuntimeException e) {
                log.error("Outbox update failed. id={}", event.getId(), e);
            }
        }
    }
}
