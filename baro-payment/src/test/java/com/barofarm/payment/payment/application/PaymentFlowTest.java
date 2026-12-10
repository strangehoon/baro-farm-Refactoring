package com.barofarm.payment.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.barofarm.exception.CustomException;
import com.barofarm.payment.config.PaymentPersistenceConfig;
import com.barofarm.payment.payment.application.dto.request.TossPaymentConfirmCommand;
import com.barofarm.payment.payment.application.dto.response.TossPaymentConfirmInfo;
import com.barofarm.payment.payment.domain.Payment;
import com.barofarm.payment.payment.domain.PaymentOutboxEvent;
import com.barofarm.payment.payment.domain.PaymentStatus;
import com.barofarm.payment.payment.exception.PaymentErrorCode;
import com.barofarm.payment.payment.infrastructure.PaymentJpaRepository;
import com.barofarm.payment.payment.infrastructure.PaymentOutboxEventJpaRepository;
import com.barofarm.payment.payment.infrastructure.PaymentOutboxEventRepositoryAdapter;
import com.barofarm.payment.payment.infrastructure.PaymentRepositoryAdapter;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentClient;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentUncertainException;
import com.barofarm.payment.payment.infrastructure.rest.dto.TossPaymentResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({PaymentPersistenceConfig.class, PaymentOrchestrator.class, PaymentTransactionService.class,
    PaymentRepositoryAdapter.class, PaymentOutboxEventRepositoryAdapter.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentFlowTest {
    @Autowired private PaymentOrchestrator checkout;
    @Autowired private PaymentTransactionService transactions;
    @Autowired private PaymentJpaRepository payments;
    @Autowired private PaymentOutboxEventJpaRepository outbox;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private TossPaymentClient toss;

    private final UUID buyer = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final String key = UUID.randomUUID().toString();
    private final TossPaymentConfirmCommand command = new TossPaymentConfirmCommand(key, orderId.toString(), 3000L);

    @AfterEach
    void cleanDatabase() {
        outbox.deleteAllInBatch();
        payments.deleteAllInBatch();
    }

    private TossPaymentResponse response(String status) {
        return new TossPaymentResponse(key, orderId.toString(), 3000L, "CARD", status, null, null, List.of());
    }

    private Payment storedPayment() {
        return payments.findByOrderId(orderId).orElseThrow();
    }

    private void approve() {
        when(toss.confirmOrder(command)).thenReturn(response("DONE"));
        checkout.confirmPayment(buyer, command);
    }

    private void assertTopics(String... topics) {
        assertThat(outbox.findAll()).extracting(PaymentOutboxEvent::getTopic).containsExactlyInAnyOrder(topics);
    }

    @Nested
    @DisplayName("토스 결제 승인")
    class Confirmation {
        @Test
        @DisplayName("동일 승인 요청은 확정된 결제를 반환하며 토스 호출과 승인 이벤트는 한 번뿐이다")
        void confirmOnce() {
            approve();
            TossPaymentConfirmInfo repeated = checkout.confirmPayment(buyer, command).data();

            assertThat(repeated.status()).isEqualTo(PaymentStatus.CONFIRMED);
            assertThat(storedPayment().getAmount()).isEqualTo(3000L);
            assertThat(payments.count()).isOne();
            verify(toss).confirmOrder(command);
            assertTopics("payment-confirmed");
        }

        @Test
        @DisplayName("승인이 명확히 거절되면 실패를 저장하고 재고 확정 이벤트를 만들지 않는다")
        void denyApproval() {
            CustomException denial = new CustomException(PaymentErrorCode.TOSS_PAYMENT_INVALID_REQUEST);
            when(toss.confirmOrder(command)).thenThrow(denial);

            assertThatThrownBy(() -> checkout.confirmPayment(buyer, command)).isSameAs(denial);
            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.FAILED);
            assertTopics();
        }

        @ParameterizedTest(name = "토스 {0} → 결제 {1}")
        @CsvSource({"DONE,CONFIRMED", "ABORTED,FAILED", "EXPIRED,FAILED", "CANCELED,REFUNDED"})
        @DisplayName("응답 유실 후 생성 시각이 기록된 미확정 결제를 다시 조회해 최종 상태를 반영한다")
        void reconcilePending(String tossStatus, PaymentStatus expected) {
            IllegalStateException timeout = new IllegalStateException("토스 조회 일시 중단");
            when(toss.confirmOrder(command)).thenThrow(new TossPaymentUncertainException(timeout));
            when(toss.findPayment(key)).thenThrow(timeout).thenReturn(response(tossStatus));

            assertThat(checkout.confirmPayment(buyer, command).data().status()).isEqualTo(PaymentStatus.PENDING);
            assertThat(storedPayment().getCreatedAt()).isNotNull();
            assertTopics();
            jdbc.update("update payment set created_at = date_sub(now(), interval 10 minute) where payment_key = ?",
                key);
            new PendingPaymentRecoveryScheduler(transactions, toss).recoverPendingPayments();

            assertThat(storedPayment().getStatus()).isEqualTo(expected);
            if (expected == PaymentStatus.CONFIRMED) {
                assertTopics("payment-confirmed");
            } else {
                assertTopics();
            }
        }
    }
}
