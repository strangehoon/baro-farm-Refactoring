package com.barofarm.order.order.application;

import static com.barofarm.order.order.exception.OrderErrorCode.ORDER_ACCESS_DENIED;
import static com.barofarm.order.order.exception.OrderErrorCode.ORDER_ITEM_NOT_FOUND;
import static com.barofarm.order.order.exception.OrderErrorCode.ORDER_NOT_CANCELABLE_STATUS;
import static com.barofarm.order.order.exception.OrderErrorCode.ORDER_NOT_FOUND;
import static com.barofarm.order.order.exception.OrderErrorCode.OUTBOX_SERIALIZATION_FAILED;

import com.barofarm.dto.CustomPage;
import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.CustomException;
import com.barofarm.order.order.application.dto.request.OrderCreateCommand;
import com.barofarm.order.order.application.dto.response.OrderCancelInfo;
import com.barofarm.order.order.application.dto.response.OrderCreateInfo;
import com.barofarm.order.order.application.dto.response.OrderDetailInfo;
import com.barofarm.order.order.application.dto.response.OrderItemInternalResponse;
import com.barofarm.order.order.domain.Order;
import com.barofarm.order.order.domain.OrderItem;
import com.barofarm.order.order.domain.OrderItemRepository;
import com.barofarm.order.order.domain.OrderOutboxEvent;
import com.barofarm.order.order.domain.OrderOutboxEventRepository;
import com.barofarm.order.order.domain.OrderRepository;
import com.barofarm.order.order.domain.OrderStatus;
import com.barofarm.order.order.infrastructure.kafka.producer.dto.OrderCancelRequestedEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final OrderOutboxEventRepository orderOutboxEventRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public OrderCreateInfo createOrder(UUID userId, UUID requestKey, OrderCreateCommand command){

        Order order = Order.of(userId, command);
        if (requestKey != null) {
            order.identifyRequest(requestKey, requestHash(command));
        }

        for (OrderCreateCommand.OrderItemCreateCommand item : command.items()) {
            order.addOrderItem(
                item.productId(),
                item.productName(),
                item.categoryCode(),
                item.sellerId(),
                item.quantity(),
                item.unitPrice(),
                item.inventoryId()
            );
        }

        Order saved = orderRepository.save(order);
        return OrderCreateInfo.from(saved);
    }

    @Transactional
    public void failAndEnqueueInventoryCancelIfPending(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
            .orElseThrow(() -> new CustomException(ORDER_NOT_FOUND));
        if (order.getStatus() != OrderStatus.PENDING) {
            return;
        }
        order.markFailed();
        enqueueInventoryCancel(orderId);
    }

    @Transactional(readOnly = true)
    public java.util.Optional<OrderCreateInfo> findRequest(UUID userId, UUID key, OrderCreateCommand command) {
        return orderRepository.findByUserIdAndRequestKey(userId, key).map(order -> {
            if (!requestHash(command).equals(order.getRequestHash())) {
                throw new CustomException(com.barofarm.order.order.exception.OrderErrorCode.ORDER_REQUEST_CONFLICT);
            }
            return OrderCreateInfo.from(order);
        });
    }

    private String requestHash(OrderCreateCommand command) {
        try {
            byte[] json = objectMapper.writeValueAsBytes(command);
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json));
        } catch (JsonProcessingException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot fingerprint order request", e);
        }
    }

    private void enqueueInventoryCancel(UUID orderId) {
        enqueueInventoryCancel(orderId, "ORDER_CREATION_FAILED");
    }

    private void enqueueInventoryCancel(UUID orderId, String reason) {
        try {
            String payload = objectMapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID(), "orderId", orderId,
                "reason", reason));
            orderOutboxEventRepository.save(OrderOutboxEvent.pending(
                "ORDER", orderId.toString(), "inventory-cancel-requested", orderId.toString(), payload));
        } catch (JsonProcessingException e) {
            throw new CustomException(OUTBOX_SERIALIZATION_FAILED);
        }
    }

    @Transactional
    public OrderCreateInfo completeReservation(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
            .orElseThrow(() -> new CustomException(ORDER_NOT_FOUND));

        if (order.getStatus() == OrderStatus.PENDING) {
            order.markAwaitingPayment();
        } else if (order.getStatus() == OrderStatus.FAILED) {
            // 복구 요청보다 재고 예약이 늦게 완료된 경우에도 예약을 해제한다.
            enqueueInventoryCancel(orderId);
        }
        return OrderCreateInfo.from(order);
    }

    @Transactional
    public boolean beginExpiration(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
            .orElseThrow(() -> new CustomException(ORDER_NOT_FOUND));
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            return false;
        }

        order.markExpirationPending();
        enqueueInventoryCancel(orderId, "AWAITING_PAYMENT_EXPIRED");
        return true;
    }

    @Transactional(readOnly = true)
    public ResponseDto<OrderDetailInfo> findOrderDetail(UUID userId, UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new CustomException(ORDER_NOT_FOUND));

        validateOwner(userId, order);
        return ResponseDto.ok(OrderDetailInfo.from(order));
    }

    @Transactional(readOnly = true)
    public ResponseDto<CustomPage<OrderDetailInfo>> findOrderList(UUID userId, Pageable pageable){
        Page<OrderDetailInfo> page = orderRepository
                .findByUserIdOrderByCreatedAtDesc(userId, pageable)
                .map(OrderDetailInfo::from);
        return ResponseDto.ok(CustomPage.from(page));
    }

    @Transactional
    public ResponseDto<OrderCancelInfo> cancelOrder(UUID userId, UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new CustomException(ORDER_NOT_FOUND));

        validateOwner(userId, order);

        if (order.getStatus().isCanceled() || order.getStatus() == OrderStatus.CANCEL_PENDING) {
            return ResponseDto.ok(OrderCancelInfo.from(order));
        }

        if (!order.getStatus().isCancelable()) {
            throw new CustomException(ORDER_NOT_CANCELABLE_STATUS);
        }
        order.markCancelPending();

        OrderCancelRequestedEvent event = new OrderCancelRequestedEvent(
            order.getId(),
            order.getTotalAmount()
        );
        try {
            String payload = objectMapper.writeValueAsString(event);
            OrderOutboxEvent outbox = OrderOutboxEvent.pending(
                "ORDER",
                order.getId().toString(),
                "order-cancel-requested",
                order.getId().toString(),
                payload
            );
            orderOutboxEventRepository.save(outbox);
        } catch (JsonProcessingException e) {
            throw new CustomException(OUTBOX_SERIALIZATION_FAILED);
        }
        return ResponseDto.ok(OrderCancelInfo.from(order));
    }

    @Transactional(readOnly = true)
    public OrderItemInternalResponse getOrderItem(UUID orderItemId) {
        OrderItem orderItem = orderItemRepository.findById(orderItemId)
                .orElseThrow(() -> new CustomException(ORDER_ITEM_NOT_FOUND));

        return OrderItemInternalResponse.from(orderItem);
    }

    private void validateOwner(UUID userId, Order order) {
        if (!order.getUserId().equals(userId)) {
            throw new CustomException(ORDER_ACCESS_DENIED);
        }
    }
}
