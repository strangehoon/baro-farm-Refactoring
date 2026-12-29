package com.barofarm.product.inventory.infrastructure.kafka.consumer.dto;

import java.util.UUID;

public record PaymentConfirmedEvent(
    UUID orderId,
    Long amount
) {}
