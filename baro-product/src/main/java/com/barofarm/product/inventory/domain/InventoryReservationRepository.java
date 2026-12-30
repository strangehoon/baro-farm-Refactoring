package com.barofarm.product.inventory.domain;

import java.util.List;
import java.util.UUID;

public interface InventoryReservationRepository {

    List<InventoryReservation> findAllByOrderId(UUID orderId);
}
