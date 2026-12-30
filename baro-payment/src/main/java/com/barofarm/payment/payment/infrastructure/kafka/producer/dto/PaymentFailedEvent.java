package com.barofarm.payment.payment.infrastructure.kafka.producer.dto;

import java.util.UUID;

public record PaymentFailedEvent(UUID orderId, UUID userId, Long amount) {}
