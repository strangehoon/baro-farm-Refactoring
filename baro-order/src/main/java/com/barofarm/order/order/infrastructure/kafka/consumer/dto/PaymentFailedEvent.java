package com.barofarm.order.order.infrastructure.kafka.consumer.dto;

import java.util.UUID;

public record PaymentFailedEvent(UUID orderId, UUID userId, Long amount) {}
