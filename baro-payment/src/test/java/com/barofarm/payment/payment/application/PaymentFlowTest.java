package com.barofarm.payment.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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
import com.barofarm.payment.payment.infrastructure.kafka.consumer.InventoryConfirmedFailEventConsumer;
import com.barofarm.payment.payment.infrastructure.kafka.consumer.dto.InventoryConfirmedFailEvent;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentClient;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentUncertainException;
import com.barofarm.payment.payment.infrastructure.rest.dto.TossPaymentResponse;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({PaymentPersistenceConfig.class, PaymentOrchestrator.class, PaymentTransactionService.class,
    RefundTransactionService.class, PaymentRepositoryAdapter.class, PaymentOutboxEventRepositoryAdapter.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentFlowTest {
    @Autowired private PaymentOrchestrator checkout;
    @Autowired private PaymentTransactionService transactions;
    @Autowired private RefundTransactionService refundTransactions;
    @Autowired private PaymentJpaRepository payments;
    @Autowired private PaymentOutboxEventJpaRepository outbox;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private TossPaymentClient toss;
    @MockitoSpyBean private PaymentRepositoryAdapter repository;

    private final UUID buyer = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final String key = UUID.randomUUID().toString();
    private final TossPaymentConfirmCommand command = new TossPaymentConfirmCommand(key, orderId.toString(), 3000L);
    private RefundOrchestrator refunds;

    @BeforeEach
    void setUp() {
        // 스케줄러의 실행 시점은 각 테스트에서 직접 제어한다.
        refunds = new RefundOrchestrator(refundTransactions, toss);
    }

    @AfterEach
    void cleanDatabase() {
        outbox.deleteAllInBatch();
        payments.deleteAllInBatch();
    }

    private TossPaymentResponse response(String status) {
        return new TossPaymentResponse(key, orderId.toString(), 3000L, "CARD", status, null, null);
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
        @DisplayName("동시 승인 요청은 같은 결제를 반환하고 토스 호출과 승인 이벤트는 한 번뿐이다")
        void concurrentConfirmationsSharePayment() throws Exception {
            // 두 요청 모두 기존 결제가 없음을 확인한 뒤 저장을 시도한다.
            CyclicBarrier barrier = new CyclicBarrier(2);
            doAnswer(invocation -> {
                Optional<?> result = (Optional<?>) invocation.callRealMethod();
                if (result.isEmpty()) {
                    barrier.await(10, TimeUnit.SECONDS);
                }
                return result;
            }).when(repository).findByOrderId(orderId);
            when(toss.confirmOrder(command)).thenReturn(response("DONE"));

            try (var executor = Executors.newFixedThreadPool(2)) {
                var first = executor.submit(() -> checkout.confirmPayment(buyer, command).data());
                var second = executor.submit(() -> checkout.confirmPayment(buyer, command).data());
                var results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));

                assertThat(results).extracting(TossPaymentConfirmInfo::id).containsOnly(storedPayment().getId());
                assertThat(results).extracting(TossPaymentConfirmInfo::status)
                    .contains(PaymentStatus.CONFIRMED).isSubsetOf(PaymentStatus.PENDING, PaymentStatus.CONFIRMED);
            }
            assertThat(payments.count()).isOne();
            verify(toss).confirmOrder(command);
            assertTopics("payment-confirmed");
        }

        @ParameterizedTest(name = "변경 필드: {0}")
        @ValueSource(strings = {"userId", "orderId", "paymentKey", "amount"})
        @DisplayName("같은 주문 또는 결제 키로 승인 정보가 달라지면 기존 결제를 유지하고 충돌로 거절한다")
        void rejectChangedConfirmation(String field) {
            approve();
            UUID requestedBuyer = field.equals("userId") ? UUID.randomUUID() : buyer;
            UUID requestedOrder = field.equals("orderId") ? UUID.randomUUID() : orderId;
            long requestedAmount = field.equals("amount") ? 3001L : command.amount();
            String requestedKey = field.equals("paymentKey") ? UUID.randomUUID().toString() : key;
            var request = new TossPaymentConfirmCommand(requestedKey, requestedOrder.toString(), requestedAmount);

            assertThatThrownBy(() -> checkout.confirmPayment(requestedBuyer, request))
                .isInstanceOfSatisfying(CustomException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.TOSS_PAYMENT_CONFLICT));

            Payment stored = storedPayment();
            assertThat(stored.getUserId()).isEqualTo(buyer);
            assertThat(stored.getAmount()).isEqualTo(command.amount());
            assertThat(stored.getStatus()).isEqualTo(PaymentStatus.CONFIRMED);
            assertThat(payments.count()).isOne();
            assertTopics("payment-confirmed");
            verify(toss).confirmOrder(command);
            verifyNoMoreInteractions(toss);
        }

        @Test
        @DisplayName("승인 거절을 다시 처리해도 실패 결과와 주문 정리 이벤트 한 건만 남는다")
        void denyApproval() {
            CustomException denial = new CustomException(PaymentErrorCode.TOSS_PAYMENT_REJECTED);
            when(toss.confirmOrder(command)).thenThrow(denial);

            assertThat(checkout.confirmPayment(buyer, command).data().status()).isEqualTo(PaymentStatus.FAILED);
            assertThat(checkout.confirmPayment(buyer, command).data().status()).isEqualTo(PaymentStatus.FAILED);
            transactions.applyResult(key, response("ABORTED"));
            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.FAILED);
            assertTopics("payment-failed");
            assertThat(outbox.findAll().getFirst().getPayload()).contains(orderId.toString(), buyer.toString(), "3000");
            verify(toss).confirmOrder(command);
        }

        @Test
        @DisplayName("처리 중인 요청은 즉시 조회하고, 거절이 확인돼야 실패를 발행한다")
        void reconcileDeclinedPayment() {
            when(toss.confirmOrder(command)).thenThrow(new CustomException(PaymentErrorCode.TOSS_PAYMENT_CONFLICT));
            when(toss.findPayment(key)).thenReturn(response("ABORTED"));

            assertThat(checkout.confirmPayment(buyer, command).data().status()).isEqualTo(PaymentStatus.FAILED);
            assertTopics("payment-failed");
        }

        @Test
        @DisplayName("결과가 불명확하고 조회한 주문이 다르면 실패 처리하지 않는다")
        void ignoreMismatchedFailure() {
            when(toss.confirmOrder(command)).thenThrow(new CustomException(PaymentErrorCode.TOSS_PAYMENT_CONFIRM_FAILED));
            when(toss.findPayment(key)).thenReturn(new TossPaymentResponse(key, UUID.randomUUID().toString(),
                3000L, "CARD", "EXPIRED", null, null));

            assertThat(checkout.confirmPayment(buyer, command).data().status()).isEqualTo(PaymentStatus.PENDING);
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
            } else if (expected == PaymentStatus.FAILED) {
                assertTopics("payment-failed");
            } else {
                assertTopics();
            }
        }
    }

    @Nested
    @DisplayName("결제 환불과 복구")
    class Refund {
        @Test
        @DisplayName("환불 응답의 주문 UUID가 대문자여도 동일한 결제로 처리한다")
        void acceptUppercaseOrderId() {
            approve();
            when(toss.refund(any())).thenReturn(new TossPaymentResponse(
                key, orderId.toString().toUpperCase(java.util.Locale.ROOT), 3000L, "CARD", "CANCELED", null, null));

            refunds.refund(orderId, true);

            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.REFUNDED);
            assertTopics("payment-confirmed", "payment-canceled");
        }

        @Test
        @DisplayName("환불 응답 금액이 다르면 환불 완료 이벤트를 발행하지 않고 복구를 기다린다")
        void deferMismatchedRefund() {
            approve();
            when(toss.refund(any())).thenReturn(new TossPaymentResponse(
                key, orderId.toString(), 3001L, "CARD", "CANCELED", null, null));

            refunds.refund(orderId, true);

            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.CONFIRMED);
            assertThat(storedPayment().getRefundState()).isEqualTo("PENDING");
            assertTopics("payment-confirmed");
        }

        @Test
        @DisplayName("중복 취소 요청에도 한 번만 환불하고 취소 이벤트 한 건을 저장한다")
        void refundOnce() {
            approve();
            when(toss.refund(any())).thenReturn(response("CANCELED"));

            refunds.refund(orderId, true);
            refunds.refund(orderId, true);

            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.REFUNDED);
            assertThat(storedPayment().getRefundState()).isEqualTo("SUCCEEDED");
            assertTopics("payment-confirmed", "payment-canceled");
            verify(toss).refund(any());
        }

        @Test
        @DisplayName("재고 확정 실패 보상은 결제를 환불하고 사용자 취소 완료 이벤트는 발행하지 않는다")
        void compensateInventoryFailure() {
            approve();
            when(toss.refund(any())).thenReturn(response("CANCELED"));

            new InventoryConfirmedFailEventConsumer(refunds).handle(new InventoryConfirmedFailEvent(orderId, 3000L));

            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.REFUNDED);
            assertThat(storedPayment().getRefundState()).isEqualTo("SUCCEEDED");
            assertTopics("payment-confirmed", "inventory-refund-result");
            assertThat(outbox.findAll()).filteredOn(e -> e.getTopic().equals("inventory-refund-result"))
                .singleElement().satisfies(e -> assertThat(e.getPayload()).contains(orderId.toString(), "SUCCEEDED"));
        }

        @ParameterizedTest
        @CsvSource({"true,payment-cancel-failed", "false,inventory-refund-result"})
        @DisplayName("환불 거절 후 여전히 승인 상태이면 결제를 유지하고 원인에 맞는 실패 이벤트를 저장한다")
        void denyRefund(boolean orderCancel, String topic) {
            approve();
            when(toss.refund(any())).thenThrow(new CustomException(PaymentErrorCode.TOSS_PAYMENT_CANCEL_FAILED));
            when(toss.findPayment(key)).thenReturn(response("DONE"));

            refunds.refund(orderId, orderCancel);

            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.CONFIRMED);
            assertThat(storedPayment().getRefundState()).isEqualTo("FAILED");
            assertTopics("payment-confirmed", topic);
            if (!orderCancel) {
                assertThat(outbox.findAll()).filteredOn(e -> e.getTopic().equals(topic)).singleElement()
                    .satisfies(e -> assertThat(e.getPayload()).contains(orderId.toString(), "FAILED"));
            }
        }

        @ParameterizedTest
        @CsvSource({"true,payment-canceled", "false,inventory-refund-result"})
        @DisplayName("환불 응답이 끊겨도 복구 시 이미 취소됐다면 토스 환불을 다시 요청하지 않는다")
        void recoverLostRefundResponse(boolean orderCancel, String topic) {
            approve();
            when(toss.refund(any())).thenThrow(new IllegalStateException("환불 응답 유실"));
            when(toss.findPayment(key)).thenReturn(response("CANCELED"));
            refunds.refund(orderId, orderCancel);
            assertThat(storedPayment().getRefundState()).isEqualTo("PENDING");
            assertTopics("payment-confirmed");
            jdbc.update("update payment set refund_recovery_at = date_sub(now(), interval 1 minute)"
                + " where payment_key = ?", key);

            refunds.recover();

            assertThat(storedPayment().getStatus()).isEqualTo(PaymentStatus.REFUNDED);
            assertThat(storedPayment().getRefundState()).isEqualTo("SUCCEEDED");
            assertTopics("payment-confirmed", topic);
            verify(toss).refund(any());
        }
    }
}
