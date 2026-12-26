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
    // 클라이언트는 Idempotency-Key 헤더에 requestKey를 담아 보낸다.
    // 서버는 userId와 requestKey 조합으로 기존 주문을 찾는다.
    //
    // 1. 최초 요청 (새 키)
    //    주문과 키를 함께 저장한 뒤 재고를 예약한다.
    // 2. 응답을 받지 못해 재시도 (같은 키)
    //    기존 주문이 있으면 재고를 다시 예약하지 않고 해당 주문을 반환한다.
    // 3. 주문 내용 변경 (새 키)
    //    상품이나 수량이 변경되면 새로운 주문이므로 클라이언트는 새로운 requestKey를 발급한다.
    @PostMapping
    public ResponseDto<OrderCreateInfo> placeOrder(
        @RequestHeader("X-User-Id") UUID userId,
        @RequestHeader(value = "Idempotency-Key", required = false) UUID requestKey,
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
