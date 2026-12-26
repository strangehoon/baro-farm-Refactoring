package com.barofarm.order.order.presentation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.CustomException;
import com.barofarm.order.common.exception.GlobalExceptionHandler;
import com.barofarm.order.order.application.OrderOrchestrator;
import com.barofarm.order.order.application.OrderService;
import com.barofarm.order.order.application.dto.response.OrderCancelInfo;
import com.barofarm.order.order.application.dto.response.OrderCreateInfo;
import com.barofarm.order.order.domain.OrderStatus;
import com.barofarm.order.order.exception.OrderErrorCode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@ActiveProfiles("test")
@WebMvcTest(OrderController.class)
@ContextConfiguration(classes = {OrderController.class, GlobalExceptionHandler.class})
class OrderControllerTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private OrderOrchestrator checkout;
    @MockitoBean private OrderService orders;

    private final UUID buyer = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();

    private String request(String receiver, String email, long quantity) {
        return """
            {"receiverName":"%s","phone":"01012345678","email":"%s","zipCode":"12345",
             "address":"서울","addressDetail":"101호","items":[{"productId":"%s","productName":"감자",
             "inventoryId":"%s","sellerId":"%s","quantity":%d,"unitPrice":3000}]}
            """.formatted(receiver, email, id, id, id, quantity);
    }

    @Nested
    @DisplayName("주문 생성 API")
    class Create {
        @Test
        @DisplayName("사용자와 요청 키를 전달하고 주문 번호와 금액, 결제 대기 상태를 반환한다")
        void create() throws Exception {
            OrderCreateInfo result = new OrderCreateInfo(id, 3000L, OrderStatus.AWAITING_PAYMENT, "구매자", "01012345678",
                "buyer@example.com", "12345", "서울", "101호", null, 1, List.of());
            given(checkout.placeOrder(eq(buyer), eq(key), any())).willReturn(ResponseDto.ok(result));

            mvc.perform(post("/api/v1/orders").header("X-User-Id", buyer).header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(request("구매자", "buyer@example.com", 1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.orderId").value(id.toString()))
                .andExpect(jsonPath("$.data.totalAmount").value(3000))
                .andExpect(jsonPath("$.data.status").value("AWAITING_PAYMENT"));
        }

        @Test
        @DisplayName("요청 키가 없으면 주문을 처리하지 않고 400을 반환한다")
        void rejectMissingKey() throws Exception {
            mvc.perform(post("/api/v1/orders").header("X-User-Id", buyer)
                    .contentType(MediaType.APPLICATION_JSON).content(request("구매자", "buyer@example.com", 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("필수 요청 헤더가 누락되었습니다: Idempotency-Key"));
            verifyNoInteractions(checkout);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "\"quantity\":null,"})
        @DisplayName("수량이 누락되거나 null이면 주문을 처리하지 않고 400을 반환한다")
        void rejectMissingQuantity(String quantityField) throws Exception {
            String body = request("구매자", "buyer@example.com", 1).replace("\"quantity\":1,", quantityField);
            mvc.perform(post("/api/v1/orders").header("X-User-Id", buyer).header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
            verifyNoInteractions(checkout);
        }

        @ParameterizedTest
        @CsvSource({
            "'',buyer@example.com,1", "구매자,bad-email,1", "구매자,buyer@example.com,0"
        })
        @DisplayName("받는 분 누락, 이메일 형식 오류, 0개 주문은 서비스 호출 전에 400으로 거절한다")
        void rejectInvalidBody(String receiver, String email, long quantity) throws Exception {
            mvc.perform(post("/api/v1/orders").header("X-User-Id", buyer).header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(request(receiver, email, quantity)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
            verifyNoInteractions(checkout);
        }
    }

    @Nested
    @DisplayName("주문 취소 API")
    class Cancel {
        @Test
        @DisplayName("취소 접수 응답에는 취소 처리 중 상태가 담긴다")
        void accept() throws Exception {
            OrderCancelInfo result = new OrderCancelInfo(id, 3000L, OrderStatus.CANCEL_PENDING, "구매자", "01012345678",
                "buyer@example.com", "12345", "서울", "101호", null, 1, List.of());
            given(orders.cancelOrder(buyer, id)).willReturn(ResponseDto.ok(result));
            mvc.perform(post("/api/v1/orders/{id}/cancel", id).header("X-User-Id", buyer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCEL_PENDING"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"ORDER_ACCESS_DENIED", "ORDER_NOT_CANCELABLE_STATUS"})
        @DisplayName("권한 오류와 취소 불가 상태를 각각 정의된 HTTP 오류로 반환한다")
        void reject(OrderErrorCode code) throws Exception {
            given(orders.cancelOrder(buyer, id)).willThrow(new CustomException(code));
            int expected = code == OrderErrorCode.ORDER_ACCESS_DENIED ? 403 : 409;
            mvc.perform(post("/api/v1/orders/{id}/cancel", id).header("X-User-Id", buyer))
                .andExpect(status().is(expected)).andExpect(jsonPath("$.status").value(expected))
                .andExpect(jsonPath("$.message").value(code.getMessage()));
        }
    }
}
