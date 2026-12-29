package com.barofarm.product.inventory.application;

import static com.barofarm.product.inventory.exception.InventoryErrorCode.ALREADY_CANCELED;
import static com.barofarm.product.inventory.exception.InventoryErrorCode.INVENTORY_NOT_FOUND;
import static com.barofarm.product.inventory.exception.InventoryErrorCode.INVENTORY_RESERVATION_NOT_FOUND;

import com.barofarm.exception.CustomException;
import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryConfirmCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryReserveCommand;
import com.barofarm.product.inventory.domain.Inventory;
import com.barofarm.product.inventory.domain.InventoryRepository;
import com.barofarm.product.inventory.domain.InventoryReservation;
import com.barofarm.product.inventory.domain.InventoryReservationRepository;
import com.barofarm.product.inventory.domain.InventoryReservationStatus;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class InventoryService {

    private final InventoryRepository inventoryRepository;
    private final InventoryReservationRepository inventoryReservationRepository;

    @Transactional
    public void reserveInventory(InventoryReserveCommand command) {
        if (isReserved(command.orderId())) {
            return;
        }

        for (InventoryReserveCommand.Item item : command.items()) {
            Inventory inventory = inventoryRepository.findById(item.inventoryId())
                .filter(stock -> stock.getProductId().equals(item.productId()))
                .orElseThrow(() -> new CustomException(INVENTORY_NOT_FOUND));

            inventory.markReserve(item.quantity());
            inventory.addInventoryReservation(
                InventoryReservation.of(command.orderId(), item.quantity())
            );
        }
    }

    @Transactional(readOnly = true)
    public boolean isReserved(UUID orderId) {
        List<InventoryReservation> reservations = inventoryReservationRepository.findAllByOrderId(orderId);
        return !reservations.isEmpty() && reservations.stream()
            .allMatch(r -> r.getInventoryReservationStatus() == InventoryReservationStatus.RESERVED);
    }

    public void confirmInventory(InventoryConfirmCommand command) {
        List<InventoryReservation> reservations =
            inventoryReservationRepository.findAllByOrderId(command.orderId());

        if (reservations.isEmpty()) {
            throw new CustomException(INVENTORY_RESERVATION_NOT_FOUND);
        }

        boolean allConfirmed = reservations.stream()
            .allMatch(r -> r.getInventoryReservationStatus() == InventoryReservationStatus.CONFIRMED);
        if (allConfirmed) {
            return;
        }

        boolean anyCanceled = reservations.stream()
            .anyMatch(r -> r.getInventoryReservationStatus() == InventoryReservationStatus.CANCELED);
        if (anyCanceled) {
            throw new CustomException(ALREADY_CANCELED);
        }

        for (InventoryReservation inventoryReservation : reservations) {
            Inventory inventory = inventoryReservation.getInventory();
            Long requestedQuantity = inventoryReservation.getReservedQuantity();

            inventory.confirm(requestedQuantity);
            inventoryReservation.confirm();
        }
    }

    @Transactional
    public void cancelInventory(InventoryCancelCommand command) {
        List<InventoryReservation> reservations =
            inventoryReservationRepository.findAllByOrderId(command.orderId());

        for (InventoryReservation inventoryReservation : reservations) {
            InventoryReservationStatus reservationStatus =
                inventoryReservation.getInventoryReservationStatus();
            if (reservationStatus == InventoryReservationStatus.CANCELED) {
                continue;
            }

            Inventory inventory = inventoryReservation.getInventory();
            Long requestedQuantity = inventoryReservation.getReservedQuantity();

            if (reservationStatus == InventoryReservationStatus.CONFIRMED) {
                inventory.restoreConfirmedQuantity(requestedQuantity);
            } else {
                inventory.markCancel(requestedQuantity);
            }
            inventoryReservation.markCancel();
        }
    }
}
