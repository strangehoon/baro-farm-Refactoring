package com.barofarm.order.order.application;

import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.CustomException;
import com.barofarm.order.order.domain.OrderStatus;
import com.barofarm.order.order.exception.OrderErrorCode;
import com.barofarm.order.order.application.dto.request.OrderCreateCommand;
import com.barofarm.order.order.application.dto.response.OrderCreateInfo;
import com.barofarm.order.order.infrastructure.rest.InventoryClient;
import com.barofarm.order.order.infrastructure.rest.dto.InventoryReserveRequest;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OrderOrchestrator {

    private final OrderService orderService;
    private final InventoryClient inventoryClient;

    public ResponseDto<OrderCreateInfo> placeOrder(UUID userId, UUID requestKey, OrderCreateCommand command) {

        Optional<OrderCreateInfo> existing = orderService.findRequest(userId, requestKey);
        if (existing.isPresent()) {
            return ResponseDto.ok(existing.get());
        }

        OrderCreateInfo orderCreateInfo;
        try {
            orderCreateInfo = orderService.createOrder(userId, requestKey, command);
        } catch (DataIntegrityViolationException insertFailure) {
            OrderCreateInfo concurrentOrder = orderService.findRequest(userId, requestKey)
                .orElseThrow(() -> insertFailure);
            return ResponseDto.ok(concurrentOrder);
        }

        try {
            InventoryReserveRequest reserveRequest = new InventoryReserveRequest(
                orderCreateInfo.orderId(),
                command.items().stream()
                    .map(i -> new InventoryReserveRequest.Item(i.productId(), i.inventoryId(), i.quantity()))
                    .toList()
            );
            inventoryClient.reserveInventory(reserveRequest);

        } catch (Exception e) {
            // 재고 예약 호출이 실패하면 PENDING 복구 스케줄러를 기다리지 않고 즉시 주문을 FAILED로 변경한다.
            // 예약은 성공했지만 응답만 유실됐을 수 있으므로 재고 예약 해제 요청도 Outbox에 저장한다.
            orderService.failAndEnqueueInventoryCancelIfPending(orderCreateInfo.orderId());
            throw e;
        }

        OrderCreateInfo result = orderService.completeReservation(orderCreateInfo.orderId());
        if (result.status() != OrderStatus.AWAITING_PAYMENT) {
            throw new CustomException(OrderErrorCode.ORDER_NOT_AWAITING_PAYMENT);
        }
        return ResponseDto.ok(result);
    }

}
