package com.barofarm.product.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.domain.Inventory;
import com.barofarm.product.inventory.domain.InventoryRepository;
import com.barofarm.product.inventory.domain.InventoryReservation;
import com.barofarm.product.inventory.domain.InventoryReservationRepository;
import com.barofarm.product.inventory.domain.InventoryReservationStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock
    private InventoryRepository inventoryRepository;

    @Mock
    private InventoryReservationRepository inventoryReservationRepository;

    @InjectMocks
    private InventoryService inventoryService;

    @Test
    void cancelReservedInventoryReleasesReservedQuantity() {
        UUID orderId = UUID.randomUUID();
        Inventory inventory = Inventory.of(UUID.randomUUID(), 10L, 1);
        inventory.markReserve(2L);
        InventoryReservation reservation = InventoryReservation.of(orderId, 2L);
        inventory.addInventoryReservation(reservation);
        when(inventoryReservationRepository.findAllByOrderId(orderId)).thenReturn(List.of(reservation));

        inventoryService.cancelInventory(InventoryCancelCommand.of(orderId));

        assertThat(inventory.getQuantity()).isEqualTo(10L);
        assertThat(inventory.getReservedQuantity()).isZero();
        assertThat(reservation.getInventoryReservationStatus()).isEqualTo(InventoryReservationStatus.CANCELED);
    }

    @Test
    void cancelConfirmedInventoryRestoresCommittedQuantity() {
        UUID orderId = UUID.randomUUID();
        Inventory inventory = Inventory.of(UUID.randomUUID(), 10L, 1);
        inventory.markReserve(2L);
        inventory.confirm(2L);
        InventoryReservation reservation = InventoryReservation.of(orderId, 2L);
        reservation.confirm();
        inventory.addInventoryReservation(reservation);
        when(inventoryReservationRepository.findAllByOrderId(orderId)).thenReturn(List.of(reservation));

        inventoryService.cancelInventory(InventoryCancelCommand.of(orderId));

        assertThat(inventory.getQuantity()).isEqualTo(10L);
        assertThat(inventory.getReservedQuantity()).isZero();
        assertThat(reservation.getInventoryReservationStatus()).isEqualTo(InventoryReservationStatus.CANCELED);
    }

    @Test
    void cancelConfirmedInventoryIsIdempotent() {
        UUID orderId = UUID.randomUUID();
        Inventory inventory = Inventory.of(UUID.randomUUID(), 10L, 1);
        inventory.markReserve(2L);
        inventory.confirm(2L);
        InventoryReservation reservation = InventoryReservation.of(orderId, 2L);
        reservation.confirm();
        inventory.addInventoryReservation(reservation);
        when(inventoryReservationRepository.findAllByOrderId(orderId)).thenReturn(List.of(reservation));
        InventoryCancelCommand command = InventoryCancelCommand.of(orderId);

        inventoryService.cancelInventory(command);
        inventoryService.cancelInventory(command);

        assertThat(inventory.getQuantity()).isEqualTo(10L);
        assertThat(inventory.getReservedQuantity()).isZero();
    }
}
