package com.barofarm.order.order.infrastructure.kafka.consumer;

import com.barofarm.order.order.application.OrderService;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.PaymentFailedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentFailedConsumer {
    private final OrderService orderService;

    @KafkaListener(topics = "payment-failed", groupId = "order-service.payment-failed",
        properties = {
            "spring.json.value.default.type=com.barofarm.order.order.infrastructure.kafka.consumer.dto.PaymentFailedEvent",
            "auto.offset.reset=earliest"
        })
    @RetryableTopic(attempts = "3", backoff = @Backoff(delay = 1000, multiplier = 2))
    public void handle(PaymentFailedEvent event) {
        orderService.failAwaitingPayment(event.orderId(), event.userId(), event.amount());
    }
}
