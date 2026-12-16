package com.barofarm.order.order.infrastructure.kafka.producer;

import com.barofarm.order.order.domain.OrderOutboxEvent;
import com.barofarm.order.order.domain.OrderOutboxStatus;
import com.barofarm.order.order.infrastructure.OrderOutboxEventJpaRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class OrderOutboxPublisher {
    private final OrderOutboxEventJpaRepository outboxRepository;
    @Qualifier("stringKafkaTemplate")
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Scheduled(fixedDelay = 2000L)
    public void publishOrderEvents() {
        List<OrderOutboxEvent> events =
            outboxRepository.findTop100ByStatusOrderByCreatedAtAsc(OrderOutboxStatus.PENDING);
        for (OrderOutboxEvent event : events) {
            try {
                kafkaTemplate.send(event.getTopic(), event.getCorrelationId(), event.getPayload()).join();
                event.markSent();
            } catch (RuntimeException e) {
                log.error("Outbox send failed. id={}, topic={}", event.getId(), event.getTopic(), e);
                event.recordFailure(e.toString());
            }
            try {
                outboxRepository.save(event);
            } catch (RuntimeException e) {
                log.error("Outbox update failed. id={}", event.getId(), e);
            }
        }
    }
}
