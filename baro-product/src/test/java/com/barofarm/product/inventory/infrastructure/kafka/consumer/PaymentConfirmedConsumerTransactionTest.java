package com.barofarm.product.inventory.infrastructure.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.barofarm.exception.CustomException;
import com.barofarm.product.inventory.application.InventoryFacadeService;
import com.barofarm.product.inventory.application.InventoryService;
import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.domain.InventoryOutboxEvent;
import com.barofarm.product.inventory.domain.InventoryOutboxEventRepository;
import com.barofarm.product.inventory.exception.InventoryErrorCode;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.dto.PaymentCanceledEvent;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.dto.PaymentConfirmedEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class PaymentConfirmedConsumerTransactionTest {
    private final InventoryService service = mock(InventoryService.class);
    private final InventoryFacadeService facade = new InventoryFacadeService(service);
    private final InventoryOutboxEventRepository outbox = mock(InventoryOutboxEventRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final PaymentConfirmedConsumer consumer = new PaymentConfirmedConsumer(facade, mapper, outbox);
    private final UUID orderId = UUID.randomUUID();
    private final PaymentConfirmedEvent event = new PaymentConfirmedEvent(orderId, 100L);

    @Test
    @DisplayName("재고 확정 락 충돌은 한 번만 시도하고 보상 없이 Kafka에 전파한다")
    void propagateLockConflict() {
        var failure = new ObjectOptimisticLockingFailureException("inventory conflict", null);
        doThrow(failure).when(service).confirmInventory(any());

        assertThatThrownBy(() -> consumer.handle(event)).isSameAs(failure);
        verify(service).confirmInventory(any());
        verify(service, never()).cancelInventory(any());
        verifyNoInteractions(outbox);
    }

    @Test
    @DisplayName("예약 내역이 없으면 해제를 시도하고 재고 확정 실패 이벤트를 저장한다")
    void compensateMissingReservation() {
        doThrow(new CustomException(InventoryErrorCode.INVENTORY_RESERVATION_NOT_FOUND))
            .when(service).confirmInventory(any());

        consumer.handle(event);

        var captor = ArgumentCaptor.forClass(InventoryOutboxEvent.class);
        verify(outbox).save(captor.capture());
        verify(service).cancelInventory(InventoryCancelCommand.of(orderId));
        assertThat(captor.getValue().getTopic()).isEqualTo("inventory-confirmed-fail");
    }

    @Test
    @DisplayName("보상 중 락 충돌은 실패 이벤트 저장 없이 Kafka에 전파한다")
    void propagateCompensationFailure() {
        doThrow(new CustomException(InventoryErrorCode.INSUFFICIENT_STOCK)).when(service).confirmInventory(any());
        var failure = new ObjectOptimisticLockingFailureException("cancel conflict", null);
        doThrow(failure).when(service).cancelInventory(any());

        assertThatThrownBy(() -> consumer.handle(event)).isSameAs(failure);
        verify(service).cancelInventory(any());
        verifyNoInteractions(outbox);
    }

    @Test
    @DisplayName("재고 해제와 결제 취소 컨슈머는 각각 한 번만 취소를 시도한다")
    void propagateCancelConflicts() {
        var failure = new ObjectOptimisticLockingFailureException("cancel conflict", null);
        doThrow(failure).when(service).cancelInventory(any());
        var release = new InventoryCancelRequestedConsumer(service, outbox, mapper);
        var cancel = new PaymentCancelRequestedConsumer(service, outbox, mapper);
        var request = new InventoryCancelRequestedConsumer.CancelRequest(UUID.randomUUID(), orderId, "PAYMENT_FAILED");

        assertThatThrownBy(() -> release.handle(request)).isSameAs(failure);
        assertThatThrownBy(() -> cancel.handle(new PaymentCanceledEvent(orderId, 100L))).isSameAs(failure);
        verify(service, times(2)).cancelInventory(InventoryCancelCommand.of(orderId));
        verifyNoInteractions(outbox);
    }

    @Test
    @DisplayName("HTTP 취소는 락 충돌과 데드락을 포함해 최대 세 번 시도한다")
    void retryHttpCancellation() {
        var command = InventoryCancelCommand.of(orderId);
        doThrow(new CannotAcquireLockException("deadlock"))
            .doThrow(new ObjectOptimisticLockingFailureException("conflict", null))
            .doNothing().when(service).cancelInventory(command);

        facade.cancelInventory(command);
        verify(service, times(3)).cancelInventory(command);
    }
}
