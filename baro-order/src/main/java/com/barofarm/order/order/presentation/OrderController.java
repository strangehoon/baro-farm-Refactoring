package com.barofarm.order.order.presentation;

import com.barofarm.dto.CustomPage;
import com.barofarm.dto.ResponseDto;
import com.barofarm.order.order.application.OrderOrchestrator;
import com.barofarm.order.order.application.OrderService;
import com.barofarm.order.order.application.dto.response.OrderCancelInfo;
import com.barofarm.order.order.application.dto.response.OrderCreateInfo;
import com.barofarm.order.order.application.dto.response.OrderDetailInfo;
import com.barofarm.order.order.presentation.dto.OrderCreateRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${api.v1}/orders")
@RequiredArgsConstructor
@Slf4j
public class OrderController implements OrderSwaggerApi {

    private final OrderService orderService;
    private final OrderOrchestrator orderOrchestrator;

    // [주문 요청 멱등성]
    // 클라이언트는 주문 본문(배송 정보·상품 목록)의 SHA-256 해시를 저장된 값과 비교한다.
    // 해시가 같으면 기존 requestKey(UUID)를 재사용하고, 키가 없거나 내용이 바뀌면 새로 발급한다.
    // 서버는 같은 userId와 requestKey의 주문이 있으면 재고를 다시 예약하지 않고 반환한다.
    @PostMapping
    public ResponseDto<OrderCreateInfo> placeOrder(
        @RequestHeader("X-User-Id") UUID userId,
        @RequestHeader("Idempotency-Key") UUID requestKey,
        @Valid @RequestBody OrderCreateRequest request) {
        return orderOrchestrator.placeOrder(userId, requestKey, request.toCommand());
    }

    @GetMapping("/{orderId}")
    public ResponseDto<OrderDetailInfo> findOrderDetail(
        @RequestHeader("X-User-Id") UUID userId,
        @PathVariable("orderId") UUID orderId) {
        return orderService.findOrderDetail(userId, orderId);
    }

    @GetMapping
    public ResponseDto<CustomPage<OrderDetailInfo>> findOrderList(
        @RequestHeader("X-User-Id") UUID userId,
        Pageable pageable) {
        return orderService.findOrderList(userId, pageable);
    }

    @PostMapping("/{orderId}/cancel")
    public ResponseDto<OrderCancelInfo> cancelOrder(
        @RequestHeader("X-User-Id") UUID userId,
        @PathVariable("orderId") UUID orderId) {
        return orderService.cancelOrder(userId, orderId);
    }
}
