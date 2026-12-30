package com.barofarm.product.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.barofarm.exception.CustomException;
import com.barofarm.product.config.ProductPersistenceConfig;
import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryReserveCommand;
import com.barofarm.product.inventory.domain.Inventory;
import com.barofarm.product.inventory.domain.InventoryOutboxEvent;
import com.barofarm.product.inventory.domain.InventoryReservation;
import com.barofarm.product.inventory.domain.InventoryReservationStatus;
import com.barofarm.product.inventory.exception.InventoryErrorCode;
import com.barofarm.product.inventory.infrastructure.InventoryJpaRepository;
import com.barofarm.product.inventory.infrastructure.InventoryOutboxEventJpaRepository;
import com.barofarm.product.inventory.infrastructure.InventoryOutboxEventRepositoryAdapter;
import com.barofarm.product.inventory.infrastructure.InventoryRepositoryAdapter;
import com.barofarm.product.inventory.infrastructure.InventoryReservationJpaRepository;
import com.barofarm.product.inventory.infrastructure.InventoryReservationRepositoryAdapter;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.InventoryCancelRequestedConsumer;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.PaymentCanceledConsumer;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.PaymentConfirmedConsumer;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.dto.PaymentCanceledEvent;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.dto.PaymentConfirmedEvent;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest(properties = {
    "spring.datasource.url=jdbc:tc:mysql:8.0:///baro_inventory_test",
    "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({ProductPersistenceConfig.class, InventoryFacadeService.class, InventoryService.class,
    InventoryRepositoryAdapter.class, InventoryReservationRepositoryAdapter.class,
    InventoryOutboxEventRepositoryAdapter.class, PaymentConfirmedConsumer.class, PaymentCanceledConsumer.class,
    InventoryCancelRequestedConsumer.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class InventoryReservationFlowTest {
    @Autowired private InventoryService inventoryService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private InventoryJpaRepository inventories;
    @Autowired private InventoryReservationJpaRepository reservations;
    @Autowired private InventoryOutboxEventJpaRepository outbox;
    @MockitoSpyBean private InventoryOutboxEventRepositoryAdapter outboxAdapter;
    @Autowired private PaymentConfirmedConsumer confirmed;
    @Autowired private InventoryCancelRequestedConsumer expiration;
    @Autowired private PaymentCanceledConsumer canceled;

    private final UUID orderId = UUID.randomUUID();

    @AfterEach
    void cleanDatabase() {
        outbox.deleteAllInBatch();
        reservations.deleteAllInBatch();
        inventories.deleteAllInBatch();
    }

    private InventoryReserveCommand.Item line(Inventory inventory, long quantity) {
        return new InventoryReserveCommand.Item(inventory.getProductId(), inventory.getId(), quantity);
    }

    private void assertStock(Inventory inventory, long total, long reserved) {
        Inventory stored = inventories.findById(inventory.getId()).orElseThrow();
        assertThat(stored.getQuantity()).isEqualTo(total);
        assertThat(stored.getReservedQuantity()).isEqualTo(reserved);
    }

    @Nested
    @DisplayName("재고 예약과 확정")
    class Reservation {
        @Test
        @DisplayName("예약이 없는 주문을 취소해도 다른 주문의 예약 재고는 유지된다")
        void cancelMissingReservation() {
            Inventory stock = inventories.save(Inventory.of(UUID.randomUUID(), 2L, 1));
            inventoryService.reserveInventory(new InventoryReserveCommand(orderId, List.of(line(stock, 1))));

            inventoryService.cancelInventory(InventoryCancelCommand.of(UUID.randomUUID()));

            assertStock(stock, 2, 1);
            assertThat(reservations.findAllByOrderId(orderId))
                .extracting(InventoryReservation::getInventoryReservationStatus)
                .containsExactly(InventoryReservationStatus.RESERVED);
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName("주문 만료 요청이 결제 승인 전후 어느 때 도착해도 재고가 원복된다")
        void restoreExpiredReservation(boolean expirationFirst) {
            Inventory stock = inventories.save(Inventory.of(UUID.randomUUID(), 1L, 1));
            inventoryService.reserveInventory(new InventoryReserveCommand(orderId, List.of(line(stock, 1))));
            var cancel = new InventoryCancelRequestedConsumer.CancelRequest(
                UUID.randomUUID(), orderId, "AWAITING_PAYMENT_EXPIRED");
            var payment = new PaymentConfirmedEvent(orderId, 3000L);

            if (expirationFirst) {
                expiration.handle(cancel);
                confirmed.handle(payment);
            } else {
                confirmed.handle(payment);
                assertStock(stock, 0, 0);
                expiration.handle(cancel);
            }

            assertStock(stock, 1, 0);
            assertThat(reservations.findAllByOrderId(orderId))
                .extracting(InventoryReservation::getInventoryReservationStatus)
                .containsExactly(InventoryReservationStatus.CANCELED);
            assertThat(outbox.findAll()).extracting(InventoryOutboxEvent::getTopic)
                .containsExactlyInAnyOrder("inventory-canceled",
                    expirationFirst ? "inventory-confirmed-fail" : "inventory-confirmed");
        }

        @Test
        @DisplayName("커밋 시 버전 충돌은 재고와 아웃박스를 함께 롤백하고 메시지 재처리 시 한 번만 확정한다")
        void replayAfterCommitConflict() {
            Inventory stock = inventories.save(Inventory.of(UUID.randomUUID(), 3L, 1));
            inventoryService.reserveInventory(new InventoryReserveCommand(orderId, List.of(line(stock, 2))));
            var event = new PaymentConfirmedEvent(orderId, 3000L);
            // 첫 처리에서만 영속성 컨텍스트가 읽은 버전과 DB 버전을 다르게 만든다.
            doAnswer(invocation -> {
                jdbc.update("update inventory set version = version + 1 where id = uuid_to_bin(?)",
                    stock.getId().toString());
                return invocation.callRealMethod();
            }).doCallRealMethod().when(outboxAdapter).save(any());

            assertThatThrownBy(() -> confirmed.handle(event)).isInstanceOf(ObjectOptimisticLockingFailureException.class);
            assertStock(stock, 3, 2);
            assertThat(reservations.findAllByOrderId(orderId))
                .extracting(InventoryReservation::getInventoryReservationStatus)
                .containsExactly(InventoryReservationStatus.RESERVED);
            assertThat(outbox.count()).isZero();

            confirmed.handle(event);
            assertStock(stock, 1, 0);
            assertThat(outbox.findAll()).extracting(InventoryOutboxEvent::getTopic)
                .containsExactly("inventory-confirmed");
        }

        @Test
        @DisplayName("마지막 한 개를 중복 예약해도 한 건만 생기며 승인 후 차감하고 환불 후 복원한다")
        void reserveConfirmAndRestoreLastItem() {
            Inventory stock = inventories.save(Inventory.of(UUID.randomUUID(), 1L, 1));
            InventoryReserveCommand command = new InventoryReserveCommand(orderId, List.of(line(stock, 1)));

            inventoryService.reserveInventory(command);
            inventoryService.reserveInventory(command);
            assertStock(stock, 1, 1);
            assertThat(reservations.findAllByOrderId(orderId)).hasSize(1);

            confirmed.handle(new PaymentConfirmedEvent(orderId, 3000L));
            assertStock(stock, 0, 0);
            canceled.handle(new PaymentCanceledEvent(orderId, 3000L));

            assertStock(stock, 1, 0);
            assertThat(reservations.findAllByOrderId(orderId))
                .extracting(InventoryReservation::getInventoryReservationStatus)
                .containsExactly(InventoryReservationStatus.CANCELED);
            assertThat(outbox.findAll()).extracting(InventoryOutboxEvent::getTopic)
                .containsExactlyInAnyOrder("inventory-confirmed", "inventory-canceled");
        }

        @Test
        @DisplayName("결제 승인 후 실재고가 부족하면 예약을 해제하고 확정 실패 이벤트를 저장한다")
        void releaseReservationWhenConfirmationFails() {
            Inventory stock = inventories.save(Inventory.of(UUID.randomUUID(), 3L, 1));
            inventoryService.reserveInventory(new InventoryReserveCommand(orderId, List.of(line(stock, 2))));
            // 예약 후 실재고가 부족해진 상태에서 실제 확정 실패 경로를 실행한다.
            jdbc.update("update inventory set quantity = 1 where id = uuid_to_bin(?)", stock.getId().toString());
            assertStock(stock, 1, 2);

            confirmed.handle(new PaymentConfirmedEvent(orderId, 3000L));

            assertStock(stock, 1, 0);
            assertThat(reservations.findAllByOrderId(orderId))
                .extracting(InventoryReservation::getInventoryReservationStatus)
                .containsExactly(InventoryReservationStatus.CANCELED);
            assertThat(outbox.findAll()).singleElement().satisfies(event -> {
                assertThat(event.getTopic()).isEqualTo("inventory-confirmed-fail");
                assertThat(event.getCorrelationId()).isEqualTo(orderId.toString());
            });
        }

        @Test
        @DisplayName("다른 상품의 재고 ID가 포함되면 주문 전체의 재고 예약을 롤백한다")
        void rollBackAllItemsWhenInventoryBelongsToAnotherProduct() {
            Inventory first = inventories.save(Inventory.of(UUID.randomUUID(), 2L, 1));
            Inventory second = inventories.save(Inventory.of(UUID.randomUUID(), 3L, 1));
            var mismatched = new InventoryReserveCommand.Item(UUID.randomUUID(), second.getId(), 1L);
            var command = new InventoryReserveCommand(orderId, List.of(line(first, 1), mismatched));

            assertThatThrownBy(() -> inventoryService.reserveInventory(command))
                .isInstanceOfSatisfying(CustomException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(InventoryErrorCode.INVENTORY_NOT_FOUND));
            assertStock(first, 2, 0);
            assertStock(second, 3, 0);
            assertThat(reservations.findAllByOrderId(orderId)).isEmpty();
        }

        @Test
        @DisplayName("두 번째 상품의 수량이 부족하면 첫 번째 상품의 예약도 롤백된다")
        void rollBackAllItemsWhenOneIsShort() {
            Inventory first = inventories.save(Inventory.of(UUID.randomUUID(), 2L, 1));
            Inventory second = inventories.save(Inventory.of(UUID.randomUUID(), 1L, 1));
            InventoryReserveCommand command = new InventoryReserveCommand(orderId, List.of(line(first, 1), line(second, 2)));

            assertThatThrownBy(() -> inventoryService.reserveInventory(command))
                .isInstanceOfSatisfying(CustomException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(InventoryErrorCode.INSUFFICIENT_STOCK));
            assertStock(first, 2, 0);
            assertStock(second, 1, 0);
            assertThat(reservations.findAllByOrderId(orderId)).isEmpty();
        }
    }
}
