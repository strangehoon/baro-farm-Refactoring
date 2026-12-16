package com.barofarm.payment.payment.infrastructure.kafka.producer;

import com.barofarm.payment.payment.domain.PaymentOutboxEvent;
import com.barofarm.payment.payment.domain.PaymentOutboxStatus;
import com.barofarm.payment.payment.infrastructure.PaymentOutboxEventJpaRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class PaymentOutboxPublisher {

    private final PaymentOutboxEventJpaRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Scheduled(fixedDelay = 2000L)
    public void publishOutboxEvents() {
        List<PaymentOutboxEvent> events =
            outboxRepository.findTop100ByStatusOrderByCreatedAtAsc(PaymentOutboxStatus.PENDING);
        for (PaymentOutboxEvent event : events) {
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
