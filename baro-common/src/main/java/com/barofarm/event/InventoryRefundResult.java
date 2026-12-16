package com.barofarm.event;

import java.util.UUID;

public record InventoryRefundResult(UUID orderId, Outcome outcome) {
    public enum Outcome {
        SUCCEEDED, FAILED
    }
}
