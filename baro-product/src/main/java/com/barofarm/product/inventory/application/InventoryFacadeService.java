package com.barofarm.product.inventory.application;

import static com.barofarm.product.inventory.exception.InventoryErrorCode.RESERVATION_RETRY_EXCEEDED;

import com.barofarm.exception.CustomException;
import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryConfirmCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryReserveCommand;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class InventoryFacadeService {

    private static final int MAX_RETRY = 3;

    private final InventoryService inventoryService;

    public void confirmForPaymentSaga(UUID orderId) {
        try {
            confirmInventory(InventoryConfirmCommand.of(orderId));
        } catch (CustomException e) {
            if (e.getErrorCode() == RESERVATION_RETRY_EXCEEDED) {
                throw e;
            }
            cancelInventory(InventoryCancelCommand.of(orderId));
            throw e;
        }
    }

    public void reserveInventory(InventoryReserveCommand command) {
        for (int attempt = 1; attempt <= MAX_RETRY; attempt++) {
            try {
                inventoryService.reserveInventory(command);
                return;
            } catch (DataIntegrityViolationException e) {
                // 커밋 중 중복 키 충돌이 발생하면 롤백 후 별도 트랜잭션에서 기존 예약을 확인한다.
                if (!inventoryService.isReserved(command.orderId())) {
                    throw e;
                }
                return;
            } catch (ObjectOptimisticLockingFailureException | CannotAcquireLockException e) {
                // 낙관적 락 충돌이나 데드락이 발생하면 새 트랜잭션에서 재고를 다시 읽는다.
                if (attempt == MAX_RETRY) {
                    throw new CustomException(RESERVATION_RETRY_EXCEEDED);
                }
            }
        }
    }

    public void confirmInventory(InventoryConfirmCommand command) {
        retry(() -> inventoryService.confirmInventory(command));
    }

    public void cancelInventory(InventoryCancelCommand command) {
        retry(() -> inventoryService.cancelInventory(command));
    }

    private void retry(Runnable action) {
        int tryCount = 0;

        while (tryCount < MAX_RETRY) {
            try {
                action.run();
                return;
            } catch (ObjectOptimisticLockingFailureException e) {
                tryCount++;
            }
        }

        throw new CustomException(RESERVATION_RETRY_EXCEEDED);
    }
}
