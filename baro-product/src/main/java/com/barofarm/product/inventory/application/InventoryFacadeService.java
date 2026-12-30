package com.barofarm.product.inventory.application;

import static com.barofarm.product.inventory.exception.InventoryErrorCode.RESERVATION_RETRY_EXCEEDED;

import com.barofarm.exception.CustomException;
import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryConfirmCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryReserveCommand;
import com.barofarm.product.inventory.exception.InventoryErrorCode;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class InventoryFacadeService {

    private static final int MAX_ATTEMPTS = 3;
    private static final Set<InventoryErrorCode> CONFIRMATION_FAILURES = Set.of(
        InventoryErrorCode.INVENTORY_RESERVATION_NOT_FOUND,
        InventoryErrorCode.ALREADY_CANCELED,
        InventoryErrorCode.INSUFFICIENT_STOCK,
        InventoryErrorCode.RESERVED_QUANTITY_NOT_ENOUGH
    );

    private final InventoryService inventoryService;

    // 재고 확정에 성공하면 true, 확정 실패 후 예약 해제를 처리하면 false를 반환한다.
    // 기술적 오류나 예약 해제 중 발생한 예외는 전파하여 Kafka 컨슈머가 트랜잭션 전체를 재시도한다.
    public boolean confirmForPaymentSaga(UUID orderId) {
        try {
            inventoryService.confirmInventory(InventoryConfirmCommand.of(orderId));
            return true;
        } catch (CustomException e) {
            if (!CONFIRMATION_FAILURES.contains(e.getErrorCode())) {
                throw e;
            }
            inventoryService.cancelInventory(InventoryCancelCommand.of(orderId));
            return false;
        }
    }

    public void reserveInventory(InventoryReserveCommand command) {
        try {
            retryHttpOperation(() -> inventoryService.reserveInventory(command));
        } catch (DataIntegrityViolationException e) {
            // 중복 키 충돌로 롤백된 뒤 별도 트랜잭션에서 기존 예약을 확인한다.
            if (!inventoryService.isReserved(command.orderId())) {
                throw e;
            }
        }
    }

    public void cancelInventory(InventoryCancelCommand command) {
        retryHttpOperation(() -> inventoryService.cancelInventory(command));
    }

    // HTTP 요청은 서비스 트랜잭션이 끝난 뒤 새 트랜잭션에서 다시 시도한다.
    private void retryHttpOperation(Runnable action) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                action.run();
                return;
            } catch (ObjectOptimisticLockingFailureException | CannotAcquireLockException e) {
                if (attempt == MAX_ATTEMPTS) {
                    throw new CustomException(RESERVATION_RETRY_EXCEEDED);
                }
            }
        }
    }
}
