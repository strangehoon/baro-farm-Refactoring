package com.barofarm.order.order.infrastructure.kafka.consumer;

import static com.barofarm.order.order.exception.OrderErrorCode.ORDER_NOT_FOUND;

import com.barofarm.exception.CustomException;
import com.barofarm.order.order.domain.Order;
import com.barofarm.order.order.domain.OrderOutboxEvent;
import com.barofarm.order.order.domain.OrderOutboxEventRepository;
import com.barofarm.order.order.domain.OrderRepository;
import com.barofarm.order.order.domain.OrderStatus;
import com.barofarm.order.order.exception.OrderErrorCode;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryConfirmedEvent;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryConfirmedFailEvent;
import com.barofarm.order.order.infrastructure.kafka.producer.dto.OrderConfirmedEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class InventoryConfirmedConsumer {

    private final OrderRepository orderRepository;
    private final ObjectMapper objectMapper;
    private final OrderOutboxEventRepository orderOutboxEventRepository;

    @KafkaListener(
        topics = "inventory-confirmed",
        groupId = "order-service.inventory-confirmed",
        properties = {
            "spring.json.value.default.type="
                + "com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryConfirmedEvent"
        }
    )
    @RetryableTopic(
        attempts = "3",
        backoff = @Backoff(delay = 1000, multiplier = 2)
    )
    @Transactional
    public void handle(InventoryConfirmedEvent event) {
        UUID orderId = event.orderId();
        Order order = orderRepository.findByIdForUpdate(orderId)
            .orElseThrow(() -> new CustomException(ORDER_NOT_FOUND));

        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            if (order.getStatus() == OrderStatus.EXPIRATION_PENDING
                || order.getStatus() == OrderStatus.EXPIRED) {
                enqueueRefund(order);
            }
            return;
        }

        order.markConfirmed();

        try {
            OrderConfirmedEvent dto = OrderConfirmedEvent.of(event, order);
            String payload = objectMapper.writeValueAsString(dto);

            OrderOutboxEvent outbox = OrderOutboxEvent.pending(
                "ORDER",
                orderId.toString(),
                "order-confirmed",
                orderId.toString(),
                payload
            );
            orderOutboxEventRepository.save(outbox);
        } catch (JsonProcessingException e) {
            throw new CustomException(OrderErrorCode.OUTBOX_SERIALIZATION_FAILED);
        }
    }

    private void enqueueRefund(Order order) {
        try {
            String payload = objectMapper.writeValueAsString(
                new InventoryConfirmedFailEvent(order.getId(), order.getTotalAmount()));
            orderOutboxEventRepository.save(OrderOutboxEvent.pending(
                "ORDER", order.getId().toString(), "inventory-confirmed-fail",
                order.getId().toString(), payload));
        } catch (JsonProcessingException e) {
            throw new CustomException(OrderErrorCode.OUTBOX_SERIALIZATION_FAILED);
        }
    }
}
