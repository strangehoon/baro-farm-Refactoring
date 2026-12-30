package com.barofarm.payment.payment.infrastructure.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.barofarm.exception.CustomException;
import com.barofarm.payment.payment.application.dto.request.TossPaymentConfirmCommand;
import com.barofarm.payment.payment.application.dto.request.TossPaymentRefundCommand;
import com.barofarm.payment.payment.config.TossPaymentProperties;
import com.barofarm.payment.payment.exception.PaymentErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class TossPaymentClientTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    @DisplayName("시크릿 키가 없으면 승인·조회·환불 모두 HTTP 요청 전에 거절한다")
    void rejectMissingSecretKey(String secretKey) {
        RestTemplate rest = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rest).build();
        TossPaymentProperties properties = new TossPaymentProperties();
        properties.setSecretKey(secretKey);
        TossPaymentClient client = new TossPaymentClient(rest, properties);

        assertThatThrownBy(() -> client.confirmOrder(new TossPaymentConfirmCommand("key", "order", 3000L)))
            .isInstanceOfSatisfying(CustomException.class, e ->
                assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.INVALID_SECRET_KEY));
        assertThatThrownBy(() -> client.findPayment("key"))
            .isInstanceOfSatisfying(CustomException.class, e ->
                assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.INVALID_SECRET_KEY));
        assertThatThrownBy(() -> client.refund(new TossPaymentRefundCommand("key", "주문 취소")))
            .isInstanceOfSatisfying(CustomException.class, e ->
                assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.INVALID_SECRET_KEY));
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({
        "403, REJECT_CARD_PAYMENT, TOSS_PAYMENT_REJECTED",
        "403, REJECT_CARD_COMPANY, TOSS_PAYMENT_REJECTED",
        "400, INVALID_STOPPED_CARD, TOSS_PAYMENT_REJECTED",
        "400, ALREADY_PROCESSING_REQUEST, TOSS_PAYMENT_CONFLICT",
        "400, ALREADY_PROCESSED_PAYMENT, TOSS_PAYMENT_CONFLICT",
        "400, PROVIDER_ERROR, TOSS_PAYMENT_CONFIRM_FAILED",
        "403, FORBIDDEN_REQUEST, TOSS_PAYMENT_CONFIRM_FAILED"
    })
    @DisplayName("승인 거절과 결과를 다시 조회해야 하는 오류를 구분한다")
    void classifyApprovalFailure(int status, String code, PaymentErrorCode expected) {
        RestTemplate rest = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rest).build();
        TossPaymentProperties properties = new TossPaymentProperties();
        properties.setSecretKey("test_secret_key");
        TossPaymentClient client = new TossPaymentClient(rest, properties);
        server.expect(requestTo("https://api.tosspayments.com/v1/payments/confirm"))
            .andRespond(withStatus(HttpStatus.valueOf(status)).contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"" + code + "\"}"));

        assertThatThrownBy(() -> client.confirmOrder(new TossPaymentConfirmCommand("key", "order", 3000L)))
            .isInstanceOfSatisfying(CustomException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
        server.verify();
    }
}
