package com.barofarm.product.inventory.infrastructure.kafka.consumer;

import com.barofarm.product.inventory.application.InventoryFacadeService;
import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.domain.InventoryOutboxEvent;
import com.barofarm.product.inventory.domain.InventoryOutboxEventRepository;
import com.barofarm.product.inventory.exception.InventoryErrorCode;
import com.barofarm.product.inventory.infrastructure.kafka.producer.dto.InventoryCanceledEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Slf4j
public class InventoryCancelRequestedConsumer {
    private final InventoryFacadeService inventoryFacadeService;
    private final InventoryOutboxEventRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public record CancelRequest(UUID eventId, UUID orderId, String reason) { }

    @KafkaListener(topics = "inventory-cancel-requested", groupId = "inventory-service.creation-cancel",
        properties = {
            "auto.offset.reset=earliest",
            "spring.json.value.default.type="
                + "com.barofarm.product.inventory.infrastructure.kafka.consumer."
                + "InventoryCancelRequestedConsumer$CancelRequest"
        })
    @RetryableTopic(attempts = "3", backoff = @Backoff(delay = 1000, multiplier = 2))
    @Transactional
    public void handle(CancelRequest event) {
        inventoryFacadeService.cancelInventory(InventoryCancelCommand.of(event.orderId()));
        if (!"AWAITING_PAYMENT_EXPIRED".equals(event.reason())) {
            return;
        }
        try {
            String payload = objectMapper.writeValueAsString(new InventoryCanceledEvent(event.orderId()));
            outboxRepository.save(InventoryOutboxEvent.pending(
                "INVENTORY", event.orderId().toString(), "inventory-canceled",
                event.orderId().toString(), payload));
        } catch (JsonProcessingException e) {
            throw new com.barofarm.exception.CustomException(InventoryErrorCode.OUTBOX_SERIALIZATION_FAILED);
        }
    }

    @DltHandler
    public void failed(CancelRequest event) {
        log.error("Inventory cancellation requires replay. eventId={}, orderId={}", event.eventId(), event.orderId());
    }
}
