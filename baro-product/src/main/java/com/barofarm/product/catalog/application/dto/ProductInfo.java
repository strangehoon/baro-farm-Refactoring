package com.barofarm.product.catalog.application.dto;

import java.util.List;
import java.util.UUID;

public record ProductInfo(
    UUID productId,
    String name,
    String categoryCode,
    UUID sellerId,
    Long price,
    List<InventoryInfo> inventories
) {
    public record InventoryInfo(UUID inventoryId, Long quantity, Long reservedQuantity, Long availableQuantity,
                                Integer unit) { }
}
