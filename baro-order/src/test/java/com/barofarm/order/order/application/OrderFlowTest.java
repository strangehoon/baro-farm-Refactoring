package com.barofarm.order.order.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.barofarm.order.order.application.dto.request.OrderCreateCommand;
import com.barofarm.order.order.application.dto.response.OrderCreateInfo;
import com.barofarm.order.order.domain.OrderOutboxEvent;
import com.barofarm.order.order.domain.OrderStatus;
import com.barofarm.order.order.infrastructure.OrderItemRepositoryAdapter;
import com.barofarm.order.order.infrastructure.OrderJpaRepository;
import com.barofarm.order.order.infrastructure.OrderOutboxEventJpaRepository;
import com.barofarm.order.order.infrastructure.OrderOutboxEventRepositoryAdapter;
import com.barofarm.order.order.infrastructure.OrderRepositoryAdapter;
import com.barofarm.order.order.infrastructure.kafka.consumer.InventoryCanceledConsumer;
import com.barofarm.order.order.infrastructure.kafka.consumer.InventoryConfirmedConsumer;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryCanceledEvent;
import com.barofarm.order.order.infrastructure.kafka.consumer.dto.InventoryConfirmedEvent;
import com.barofarm.order.order.infrastructure.rest.InventoryClient;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({OrderOrchestrator.class, OrderService.class, OrderRepositoryAdapter.class, OrderItemRepositoryAdapter.class,
    OrderOutboxEventRepositoryAdapter.class, InventoryConfirmedConsumer.class, InventoryCanceledConsumer.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class OrderFlowTest {
    @Autowired private OrderOrchestrator checkout;
    @Autowired private OrderService service;
    @Autowired private OrderJpaRepository orders;
    @Autowired private OrderOutboxEventJpaRepository outbox;
    @Autowired private InventoryConfirmedConsumer confirmed;
    @Autowired private InventoryCanceledConsumer canceled;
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
    @DisplayName("주문 취소와 만료")
    class Cancellation {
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
