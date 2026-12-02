package com.barofarm.order.order.domain;

import java.util.Optional;
import java.util.UUID;

public interface OrderItemRepository {
    Optional<OrderItem> findById(UUID id);
}
