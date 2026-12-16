package com.barofarm.payment.payment.presentation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.CustomException;
import com.barofarm.payment.payment.application.PaymentOrchestrator;
import com.barofarm.payment.payment.application.dto.request.TossPaymentConfirmCommand;
import com.barofarm.payment.payment.application.dto.response.TossPaymentConfirmInfo;
import com.barofarm.payment.payment.domain.PaymentStatus;
import com.barofarm.payment.payment.exception.PaymentErrorCode;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(PaymentController.class)
@ActiveProfiles("test")
class PaymentControllerTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private PaymentOrchestrator payments;
    private final UUID buyer = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final String url = "/api/v1/payments/toss/confirm";
    private final String body = """
        {"paymentKey":"test-key","orderId":"%s","amount":3000}
        """.formatted(orderId);

    @Nested
    @DisplayName("결제 승인 API")
    class Confirm {
        @ParameterizedTest
        @EnumSource(PaymentStatus.class)
        @DisplayName("승인 요청의 사용자와 값을 서비스에 전달하고 실제 결제 상태를 응답에 보존한다")
        void returnPaymentStatus(PaymentStatus paymentStatus) throws Exception {
            TossPaymentConfirmCommand command = new TossPaymentConfirmCommand("test-key", orderId.toString(), 3000L);
            TossPaymentConfirmInfo info = new TossPaymentConfirmInfo(UUID.randomUUID(), orderId, "test-key", 3000L,
                paymentStatus, null, null, null, null);
            given(payments.confirmPayment(buyer, command)).willReturn(ResponseDto.ok(info));
            mvc.perform(post(url).header("X-User-Id", buyer).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(paymentStatus.name()))
                .andExpect(jsonPath("$.data.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.data.amount").value(3000));
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "{", "{\"amount\":\"invalid\"}"})
        @DisplayName("요청 본문 누락과 파싱할 수 없는 JSON 또는 금액은 400으로 거절한다")
        void rejectUnreadableBody(String invalid) throws Exception {
            mvc.perform(post(url).header("X-User-Id", buyer).contentType(MediaType.APPLICATION_JSON).content(invalid))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
            verifyNoInteractions(payments);
        }

        @Test
        @DisplayName("결제 충돌은 409와 도메인 오류 메시지로 전달한다")
        void conflict() throws Exception {
            PaymentErrorCode error = PaymentErrorCode.TOSS_PAYMENT_CONFLICT;
            given(payments.confirmPayment(any(), any())).willThrow(new CustomException(error));
            mvc.perform(post(url).header("X-User-Id", buyer).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(error.getMessage()));
        }
    }
}
