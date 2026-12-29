package com.barofarm.order.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import com.barofarm.event.InventoryRefundResult;
import com.barofarm.exception.CustomException;
import com.barofarm.order.order.application.dto.request.OrderCreateCommand;
import com.barofarm.order.order.application.dto.response.OrderCreateInfo;
import com.barofarm.order.order.domain.Order;
import com.barofarm.order.order.domain.OrderOutboxEvent;
import com.barofarm.order.order.domain.OrderStatus;
import com.barofarm.order.order.exception.OrderErrorCode;
import com.barofarm.order.order.infrastructure.OrderJpaRepository;
import com.barofarm.order.order.infrastructure.OrderOutboxEventJpaRepository;
import com.barofarm.order.order.infrastructure.OrderOutboxEventRepositoryAdapter;
import com.barofarm.order.order.infrastructure.OrderRepositoryAdapter;
import com.barofarm.order.order.infrastructure.kafka.consumer.InventoryCanceledConsumer;
import com.barofarm.order.order.infrastructure.kafka.consumer.InventoryConfirmedConsumer;
import com.barofarm.order.order.infrastructure.kafka.consumer.InventoryConfirmedFailConsumer;
import com.barofarm.order.order.infrastructure.kafka.consumer.PaymentCancelFailedConsumer;
import com.barofarm.order.order.infrastructure.kafka.consumer.PaymentFailedConsumer;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryCanceledEvent;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryConfirmedEvent;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryConfirmedFailEvent;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.PaymentCancelFailedEvent;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.PaymentFailedEvent;
import com.barofarm.order.order.infrastructure.rest.InventoryClient;
import com.barofarm.order.order.infrastructure.rest.dto.InventoryReserveRequest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({OrderOrchestrator.class, OrderService.class, OrderRepositoryAdapter.class,
    OrderOutboxEventRepositoryAdapter.class, InventoryConfirmedConsumer.class, InventoryCanceledConsumer.class,
    InventoryConfirmedFailConsumer.class, PaymentCancelFailedConsumer.class, PaymentFailedConsumer.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class OrderFlowTest {
    @Autowired private OrderOrchestrator checkout;
    @Autowired private OrderService service;
    @Autowired private OrderJpaRepository orders;
    @Autowired private OrderOutboxEventJpaRepository outbox;
    @Autowired private InventoryConfirmedConsumer confirmed;
    @Autowired private InventoryCanceledConsumer canceled;
    @Autowired private InventoryConfirmedFailConsumer inventoryFailure;
    @Autowired private PaymentCancelFailedConsumer cancelFailed;
    @Autowired private PaymentFailedConsumer paymentFailed;
    @MockitoBean private InventoryClient inventory;

    private final UUID buyer = UUID.randomUUID();
    private final UUID requestKey = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();
    private final UUID inventoryId = UUID.randomUUID();
    private final UUID sellerId = UUID.randomUUID();

    @AfterEach
    void cleanDatabase() {
        outbox.deleteAllInBatch();
        orders.deleteAll();
    }

    private OrderCreateInfo place(long quantity) {
        OrderCreateCommand.OrderItemCreateCommand item = new OrderCreateCommand.OrderItemCreateCommand(
            productId, "감자", "VEGETABLE", inventoryId, sellerId, quantity, 3000L);
        OrderCreateCommand command = new OrderCreateCommand("구매자", "01012345678", "buyer@example.com",
            "12345", "서울", "101호", null, List.of(item));
        return checkout.placeOrder(buyer, requestKey, command).data();
    }

    private OrderStatus status(UUID id) {
        return orders.findById(id).orElseThrow().getStatus();
    }

    @Nested
    @DisplayName("주문 생성과 재고 예약")
    class Creation {
        @Test
        @DisplayName("주문 상세와 목록에서 주문한 상품과 수량을 함께 조회한다")
        void readOrderItemsFromOrder() {
            UUID id = place(2).orderId();

            var detail = service.findOrderDetail(buyer, id).data();
            var ordersPage = service.findOrderList(buyer, PageRequest.of(0, 10)).data();

            assertThat(detail.items()).singleElement().satisfies(item -> {
                assertThat(item.productId()).isEqualTo(productId);
                assertThat(item.quantity()).isEqualTo(2L);
            });
            assertThat(ordersPage.content()).singleElement().satisfies(order -> {
                assertThat(order.orderId()).isEqualTo(id);
                assertThat(order.items()).isEqualTo(detail.items());
            });
        }

        @Test
        @DisplayName("동일 요청을 다시 받으면 같은 결제 대기 주문을 반환하고 한 번만 예약한다")
        void reuseAwaitingOrder() {
            OrderCreateInfo first = place(1);
            OrderCreateInfo repeated = place(1);

            assertThat(repeated.orderId()).isEqualTo(first.orderId());
            assertThat(repeated.totalAmount()).isEqualTo(3000L);
            assertThat(status(first.orderId())).isEqualTo(OrderStatus.AWAITING_PAYMENT);
            assertThat(orders.count()).isOne();
            verify(inventory).reserveInventory(new InventoryReserveRequest(first.orderId(),
                List.of(new InventoryReserveRequest.Item(productId, inventoryId, 1L))));
        }

        @Test
        @DisplayName("같은 요청 키로 수량을 변경해도 최초 주문과 금액을 반환하고 재고를 다시 예약하지 않는다")
        void reuseOriginalOrderWhenQuantityChanges() {
            OrderCreateInfo first = place(1);
            OrderCreateInfo repeated = place(2);

            assertThat(repeated.orderId()).isEqualTo(first.orderId());
            assertThat(repeated.totalAmount()).isEqualTo(3000L);
            assertThat(orders.count()).isOne();
            verify(inventory).reserveInventory(any());
        }

        @Test
        @DisplayName("예약 응답이 끊기면 주문 실패와 예약 해제 요청이 DB에 남는다")
        void compensateReservationFailure() {
            IllegalStateException failure = new IllegalStateException("재고 응답 유실");
            doThrow(failure).when(inventory).reserveInventory(any());

            assertThatThrownBy(() -> place(1)).isSameAs(failure);
            Order order = orders.findByUserIdAndRequestKey(buyer, requestKey).orElseThrow();
            assertThat(order.getStatus()).isEqualTo(OrderStatus.FAILED);
            assertThat(outbox.findAll()).singleElement().satisfies(event -> {
                assertThat(event.getTopic()).isEqualTo("inventory-cancel-requested");
                assertThat(event.getCorrelationId()).isEqualTo(order.getId().toString());
            });
        }
    }

    @Nested
    @DisplayName("결제 승인 실패")
    class ApprovalFailure {
        @Test
        @DisplayName("실패 이벤트가 중복 도착해도 주문을 실패 처리하고 한 번만 예약 해제를 요청한다")
        void cancelReservationOnce() {
            UUID id = place(1).orderId();
            PaymentFailedEvent failure = new PaymentFailedEvent(id, buyer, 3000L);
            paymentFailed.handle(failure);
            paymentFailed.handle(failure);

            assertThat(status(id)).isEqualTo(OrderStatus.FAILED);
            assertThat(outbox.findAll()).singleElement().satisfies(event -> {
                assertThat(event.getTopic()).isEqualTo("inventory-cancel-requested");
                assertThat(event.getCorrelationId()).isEqualTo(id.toString());
                assertThat(event.getPayload()).contains("PAYMENT_FAILED");
            });
        }

        @Test
        @DisplayName("만료 처리가 먼저 시작되면 기존 취소 요청을 유지한다")
        void preserveExpiration() {
            UUID id = place(1).orderId();
            service.beginExpiration(id);
            paymentFailed.handle(new PaymentFailedEvent(id, buyer, 3000L));
            assertThat(status(id)).isEqualTo(OrderStatus.EXPIRATION_PENDING);
            assertThat(outbox.findAll()).singleElement()
                .satisfies(event -> assertThat(event.getPayload()).contains("AWAITING_PAYMENT_EXPIRED"));
        }

        @Test
        @DisplayName("주문자 또는 결제 금액이 다르면 주문과 예약을 유지한다")
        void rejectMismatchedFailure() {
            UUID id = place(1).orderId();
            assertThatThrownBy(() -> paymentFailed.handle(new PaymentFailedEvent(id, UUID.randomUUID(), 3000L)))
                .isInstanceOf(CustomException.class);
            assertThatThrownBy(() -> paymentFailed.handle(new PaymentFailedEvent(id, buyer, 1L)))
                .isInstanceOf(IllegalStateException.class);
            assertThat(status(id)).isEqualTo(OrderStatus.AWAITING_PAYMENT);
            assertThat(outbox.count()).isZero();
        }
    }

    @Nested
    @DisplayName("재고 확정 실패 후 환불")
    class InventoryRefund {
        @ParameterizedTest
        @CsvSource({"SUCCEEDED, REFUNDED", "FAILED, REFUND_FAILED"})
        @DisplayName("만료된 주문도 재고 확정 실패 시 환불 대기를 거쳐 환불 결과를 반영한다")
        void refundExpiredOrder(InventoryRefundResult.Outcome outcome, OrderStatus expected) {
            UUID id = place(1).orderId();
            service.beginExpiration(id);
            canceled.handle(new InventoryCanceledEvent(id));
            assertThat(status(id)).isEqualTo(OrderStatus.EXPIRED);

            inventoryFailure.handle(new InventoryConfirmedFailEvent(id, 3000L));
            assertThat(status(id)).isEqualTo(OrderStatus.REFUND_PENDING);
            inventoryFailure.handleRefundResult(new InventoryRefundResult(id, outcome));

            assertThat(status(id)).isEqualTo(expected);
        }

        @Test
        @DisplayName("만료 중 환불 대기로 전환하면 늦은 재고 해제 알림으로 만료되지 않는다")
        void preservePendingRefundDuringExpiration() {
            UUID id = place(1).orderId();
            service.beginExpiration(id);
            inventoryFailure.handle(new InventoryConfirmedFailEvent(id, 3000L));
            canceled.handle(new InventoryCanceledEvent(id));

            assertThat(status(id)).isEqualTo(OrderStatus.REFUND_PENDING);
        }

        @ParameterizedTest
        @CsvSource({
            "EXPIRATION_PENDING, SUCCEEDED, REFUNDED",
            "EXPIRATION_PENDING, FAILED, REFUND_FAILED",
            "EXPIRED, SUCCEEDED, REFUNDED",
            "EXPIRED, FAILED, REFUND_FAILED"
        })
        @DisplayName("만료 중이거나 만료된 주문에 환불 결과가 먼저 도착하면 늦은 이벤트가 결과를 덮어쓰지 않는다")
        void preserveRefundResultAfterExpiration(OrderStatus initial, InventoryRefundResult.Outcome outcome,
                                                 OrderStatus expected) {
            UUID id = place(1).orderId();
            service.beginExpiration(id);
            if (initial == OrderStatus.EXPIRED) {
                canceled.handle(new InventoryCanceledEvent(id));
            }
            assertThat(status(id)).isEqualTo(initial);

            InventoryRefundResult result = new InventoryRefundResult(id, outcome);
            inventoryFailure.handleRefundResult(result);
            assertThat(status(id)).isEqualTo(expected);
            inventoryFailure.handle(new InventoryConfirmedFailEvent(id, 3000L));
            canceled.handle(new InventoryCanceledEvent(id));
            inventoryFailure.handleRefundResult(result);

            assertThat(status(id)).isEqualTo(expected);
            assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic)
                .containsExactly("inventory-cancel-requested");
        }

        @Test
        @DisplayName("재고 실패 후 환불이 거절되면 환불 대기에서 환불 실패로 전이한다")
        void recordRefundFailure() {
            UUID id = place(1).orderId();
            inventoryFailure.handle(new InventoryConfirmedFailEvent(id, 3000L));
            assertThat(status(id)).isEqualTo(OrderStatus.REFUND_PENDING);

            inventoryFailure.handleRefundResult(new InventoryRefundResult(id, InventoryRefundResult.Outcome.FAILED));
            assertThat(status(id)).isEqualTo(OrderStatus.REFUND_FAILED);
        }

        @Test
        @DisplayName("환불 성공이 먼저 도착해도 지연되거나 중복된 이벤트가 결과를 덮어쓰지 않는다")
        void preserveEarlyRefundResult() {
            UUID id = place(1).orderId();
            InventoryRefundResult result = new InventoryRefundResult(id, InventoryRefundResult.Outcome.SUCCEEDED);

            inventoryFailure.handleRefundResult(result);
            inventoryFailure.handle(new InventoryConfirmedFailEvent(id, 3000L));
            inventoryFailure.handleRefundResult(result);

            assertThat(status(id)).isEqualTo(OrderStatus.REFUNDED);
        }
    }

    @Nested
    @DisplayName("주문 취소와 만료")
    class Cancellation {

        @RepeatedTest(10)
        @DisplayName("주문 만료와 재고 확정이 동시에 실행되면 주문 확정과 환불 요청 중 하나만 저장된다")
        void raceExpirationAndConfirmation() throws Exception {
            UUID id = place(1).orderId();
            CyclicBarrier start = new CyclicBarrier(2);
            boolean expired;
            try (var executor = Executors.newFixedThreadPool(2)) {
                var expiration = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return service.beginExpiration(id);
                });
                var confirmation = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    confirmed.handle(new InventoryConfirmedEvent(id, 3000L));
                    return null;
                });
                expired = expiration.get(30, TimeUnit.SECONDS);
                confirmation.get(30, TimeUnit.SECONDS);
            }

            assertExpirationOutcome(id, expired);
        }

        @ParameterizedTest
        @CsvSource({"true", "false"})
        @DisplayName("만료와 재고 확정 중 먼저 처리된 요청에 따라 환불 또는 주문 확정으로 끝난다")
        void verifyBothProcessingOrders(boolean expirationFirst) {
            UUID id = place(1).orderId();
            var event = new InventoryConfirmedEvent(id, 3000L);
            if (expirationFirst) {
                assertThat(service.beginExpiration(id)).isTrue();
                confirmed.handle(event);
            } else {
                confirmed.handle(event);
                assertThat(service.beginExpiration(id)).isFalse();
            }

            assertExpirationOutcome(id, expirationFirst);
        }

        private void assertExpirationOutcome(UUID id, boolean expirationStarted) {
            if (!expirationStarted) {
                assertThat(status(id)).isEqualTo(OrderStatus.CONFIRMED);
                assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic).containsExactly("order-confirmed");
                return;
            }

            assertThat(status(id)).isEqualTo(OrderStatus.EXPIRATION_PENDING);
            assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic)
                .containsExactlyInAnyOrder("inventory-cancel-requested", "inventory-confirmed-fail");
            inventoryFailure.handle(new InventoryConfirmedFailEvent(id, 3000L));
            inventoryFailure.handleRefundResult(new InventoryRefundResult(id, InventoryRefundResult.Outcome.SUCCEEDED));
            canceled.handle(new InventoryCanceledEvent(id));
            assertThat(status(id)).isEqualTo(OrderStatus.REFUNDED);
        }

        @RepeatedTest(5)
        @DisplayName("동시에 같은 주문을 취소해도 취소 요청 이벤트는 한 건만 저장된다")
        void concurrentCancellation() throws Exception {
            UUID id = place(1).orderId();
            confirmed.handle(new InventoryConfirmedEvent(id, 3000L));
            CyclicBarrier start = new CyclicBarrier(2);
            Callable<OrderStatus> cancel = () -> {
                start.await(10, TimeUnit.SECONDS);
                return service.cancelOrder(buyer, id).data().status();
            };

            try (var executor = Executors.newFixedThreadPool(2)) {
                var first = executor.submit(cancel);
                var second = executor.submit(cancel);
                assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(OrderStatus.CANCEL_PENDING);
                assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(OrderStatus.CANCEL_PENDING);
            }

            assertThat(status(id)).isEqualTo(OrderStatus.CANCEL_PENDING);
            assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic)
                .containsExactlyInAnyOrder("order-confirmed", "order-cancel-requested");
        }

        @Test
        @DisplayName("결제 대기 주문은 취소할 수 없고 환불 요청도 만들지 않는다")
        void rejectUnpaidCancellation() {
            UUID id = place(1).orderId();

            assertThatThrownBy(() -> service.cancelOrder(buyer, id)).isInstanceOfSatisfying(CustomException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELABLE_STATUS));
            assertThat(status(id)).isEqualTo(OrderStatus.AWAITING_PAYMENT);
            assertThat(outbox.count()).isZero();
        }

        @Test
        @DisplayName("다른 사용자가 취소를 요청하면 확정 주문의 상태를 유지한다")
        void rejectOtherBuyer() {
            UUID id = place(1).orderId();
            confirmed.handle(new InventoryConfirmedEvent(id, 3000L));

            assertThatThrownBy(() -> service.cancelOrder(UUID.randomUUID(), id))
                .isInstanceOfSatisfying(CustomException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_ACCESS_DENIED));
            assertThat(status(id)).isEqualTo(OrderStatus.CONFIRMED);
            assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic).containsExactly("order-confirmed");
        }

        @Test
        @DisplayName("중복 취소 요청과 재고 복원 알림에도 취소 이벤트를 한 번씩만 저장한다")
        void cancelAfterInventoryRestored() {
            UUID id = place(1).orderId();
            confirmed.handle(new InventoryConfirmedEvent(id, 3000L));
            service.cancelOrder(buyer, id);
            service.cancelOrder(buyer, id);
            assertThat(status(id)).isEqualTo(OrderStatus.CANCEL_PENDING);

            canceled.handle(new InventoryCanceledEvent(id));
            canceled.handle(new InventoryCanceledEvent(id));

            assertThat(status(id)).isEqualTo(OrderStatus.CANCELED);
            assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic)
                .containsExactlyInAnyOrder("order-confirmed", "order-cancel-requested", "order-canceled");
        }

        @Test
        @DisplayName("환불 거절 이벤트를 받으면 주문을 취소 실패로 기록한다")
        void rejectCancellation() {
            UUID id = place(1).orderId();
            confirmed.handle(new InventoryConfirmedEvent(id, 3000L));
            service.cancelOrder(buyer, id);

            cancelFailed.handle(new PaymentCancelFailedEvent(id, 3000L, "환불 거절"));

            assertThat(status(id)).isEqualTo(OrderStatus.CANCEL_FAILED);
            assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic).doesNotContain("order-canceled");
        }

        @Test
        @DisplayName("결제 대기 만료 후 재고 확정이 늦게 도착하면 주문 만료를 유지하고 환불을 요청한다")
        void refundLateConfirmation() {
            UUID id = place(1).orderId();
            service.beginExpiration(id);
            canceled.handle(new InventoryCanceledEvent(id));

            confirmed.handle(new InventoryConfirmedEvent(id, 3000L));

            assertThat(status(id)).isEqualTo(OrderStatus.EXPIRED);
            assertThat(outbox.findAll()).extracting(OrderOutboxEvent::getTopic)
                .containsExactlyInAnyOrder("inventory-cancel-requested", "inventory-confirmed-fail");
        }
    }
}
