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

        if (requestKey != null) {
            Optional<OrderCreateInfo> existing = orderService.findRequest(userId, requestKey, command);
            if (existing.isPresent()) {
                return ResponseDto.ok(existing.get());
            }
        }

        OrderCreateInfo orderCreateInfo;
        try {
            orderCreateInfo = orderService.createOrder(userId, requestKey, command);
        } catch (DataIntegrityViolationException insertFailure) {
            OrderCreateInfo existing = findConcurrentOrderOrThrow(userId, requestKey, command, insertFailure);
            return ResponseDto.ok(existing);
        }

        try {
            InventoryReserveRequest reserveRequest = new InventoryReserveRequest(
                orderCreateInfo.orderId(),
                command.items().stream()
                    .map(i -> new InventoryReserveRequest.Item(i.productId(), i.inventoryId(), i.quantity()))
                    .toList()
            );
            inventoryClient.reserveInventory(reserveRequest);

        } catch (Exception e){
            // 예약 실패 또는 응답 유실에 대비해 주문 실패 처리와 재고 취소 요청
            try {
                orderService.failAndEnqueueInventoryCancelIfPending(orderCreateInfo.orderId());
            } catch (Exception recoveryException) {
                e.addSuppressed(recoveryException);
                org.slf4j.LoggerFactory.getLogger(OrderOrchestrator.class)
                    .error("Order compensation registration failed. orderId={}",
                        orderCreateInfo.orderId(), recoveryException);
            }
            throw e;
        }

        OrderCreateInfo result = orderService.completeReservation(orderCreateInfo.orderId());
        if (result.status() != OrderStatus.AWAITING_PAYMENT) {
            throw new CustomException(OrderErrorCode.ORDER_NOT_AWAITING_PAYMENT);
        }
        return ResponseDto.ok(result);
    }

    private OrderCreateInfo findConcurrentOrderOrThrow(UUID userId, UUID requestKey, OrderCreateCommand command,
                                                       DataIntegrityViolationException insertFailure) {
        if (requestKey == null) {
            throw insertFailure;
        }
        return orderService.findRequest(userId, requestKey, command)
            .orElseThrow(() -> insertFailure);
    }
}
