package com.barofarm.product.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.barofarm.exception.CustomException;
import com.barofarm.product.config.ProductPersistenceConfig;
import com.barofarm.product.inventory.application.dto.request.InventoryReserveCommand;
import com.barofarm.product.inventory.domain.Inventory;
import com.barofarm.product.inventory.domain.InventoryReservationStatus;
import com.barofarm.product.inventory.exception.InventoryErrorCode;
import com.barofarm.product.inventory.infrastructure.InventoryJpaRepository;
import com.barofarm.product.inventory.infrastructure.InventoryRepositoryAdapter;
import com.barofarm.product.inventory.infrastructure.InventoryReservationJpaRepository;
import com.barofarm.product.inventory.infrastructure.InventoryReservationRepositoryAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest(properties = {
    "spring.datasource.url=jdbc:tc:mysql:8.0:///baro_reservation_race",
    "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ProductPersistenceConfig.class, InventoryFacadeService.class, InventoryService.class,
    InventoryRepositoryAdapter.class, InventoryReservationRepositoryAdapter.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class InventoryReservationConcurrencyTest {
    @Autowired private InventoryFacadeService facade;
    @Autowired private InventoryJpaRepository inventories;
    @Autowired private InventoryReservationJpaRepository reservations;
    @MockitoSpyBean private InventoryRepositoryAdapter repository;
    private Inventory stock;

    @AfterEach
    void cleanDatabase() {
        reservations.deleteAllInBatch();
        inventories.deleteAllInBatch();
    }

    private InventoryReserveCommand order() {
        var item = new InventoryReserveCommand.Item(stock.getProductId(), stock.getId(), 1L);
        return new InventoryReserveCommand(UUID.randomUUID(), List.of(item));
    }

    private void assertStock(long total, long reserved) {
        Inventory stored = inventories.findById(stock.getId()).orElseThrow();
        assertThat(stored.getQuantity()).isEqualTo(total);
        assertThat(stored.getReservedQuantity()).isEqualTo(reserved);
        assertThat(reservations.findAll()).hasSize((int) reserved).allSatisfy(row -> {
            assertThat(row.getReservedQuantity()).isEqualTo(1L);
            assertThat(row.getInventoryReservationStatus()).isEqualTo(InventoryReservationStatus.RESERVED);
        });
    }

    private List<RuntimeException> race(InventoryReserveCommand first, InventoryReserveCommand second)
            throws Exception {
        // 두 트랜잭션 모두 실제 재고를 조회한 후에만 예약을 진행한다. 재시도 시에는 대기하지 않는다.
        CountDownLatch bothRead = new CountDownLatch(2);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            bothRead.countDown();
            assertThat(bothRead.await(20, TimeUnit.SECONDS)).isTrue();
            return result;
        }).when(repository).findById(stock.getId());

        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> reserve(first));
            var b = pool.submit(() -> reserve(second));
            var failures = new ArrayList<RuntimeException>();
            for (var task : List.of(a, b)) {
                RuntimeException failure = task.get(40, TimeUnit.SECONDS);
                if (failure != null) {
                    failures.add(failure);
                }
            }
            return failures;
        }
    }

    private RuntimeException reserve(InventoryReserveCommand command) {
        try {
            facade.reserveInventory(command);
            return null;
        } catch (RuntimeException e) {
            return e;
        }
    }

    @Nested
    @DisplayName("마지막 한 개의 재고 예약")
    class LastItem {
        @BeforeEach
        void prepareLastItem() {
            stock = inventories.save(Inventory.of(UUID.randomUUID(), 1L, 1));
        }

        @Test
        @DisplayName("같은 주문을 순차 요청하면 두 요청 모두 성공하고 한 번만 예약한다")
        void sequentialDuplicate() {
            var command = order();
            facade.reserveInventory(command);
            facade.reserveInventory(command);
            assertStock(1, 1);
        }

        @RepeatedTest(5)
        @DisplayName("같은 주문을 동시에 예약하면 두 요청 모두 성공하고 한 번만 예약한다")
        void simultaneousDuplicate() throws Exception {
            var command = order();
            var failures = race(command, command);

            assertStock(1, 1);
            assertThat(failures).isEmpty();
            assertThat(reservations.findAllByOrderId(command.orderId())).hasSize(1);
        }

        @Test
        @DisplayName("기존 예약이 없는 무결성 오류는 성공으로 처리하지 않는다")
        void propagateUnrelatedIntegrityFailure() {
            var failure = new DataIntegrityViolationException("무결성 오류");
            doThrow(failure).when(repository).findById(stock.getId());
            var command = order();

            assertThatThrownBy(() -> facade.reserveInventory(command)).isSameAs(failure);
            assertStock(1, 0);
        }

        @Test
        @DisplayName("락 충돌이 계속되면 최초 호출 포함 세 번만 시도한다")
        void limitLockRetries() {
            doThrow(new CannotAcquireLockException("락 충돌")).when(repository).findById(stock.getId());
            var command = order();

            assertThatThrownBy(() -> facade.reserveInventory(command))
                .isInstanceOfSatisfying(CustomException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(InventoryErrorCode.RESERVATION_RETRY_EXCEEDED));
            verify(repository, times(3)).findById(stock.getId());
            assertStock(1, 0);
        }

        @RepeatedTest(5)
        @DisplayName("서로 다른 주문은 한 건만 성공하고 다른 한 건은 재고 부족으로 거절된다")
        void differentOrders() throws Exception {
            var failures = race(order(), order());

            assertStock(1, 1);
            assertThat(failures).singleElement().isInstanceOfSatisfying(CustomException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(InventoryErrorCode.INSUFFICIENT_STOCK));
        }
    }

    @Nested
    @DisplayName("두 주문을 모두 처리할 수 있는 재고")
    class EnoughStock {
        @RepeatedTest(5)
        @DisplayName("재고가 두 개면 각각 한 개를 요청한 두 주문이 모두 성공한다")
        void bothOrdersShouldSucceed() throws Exception {
            stock = inventories.save(Inventory.of(UUID.randomUUID(), 2L, 1));
            var first = order();
            var second = order();
            var failures = race(first, second);

            assertThat(failures).isEmpty();
            assertStock(2, 2);
            assertThat(reservations.findAllByOrderId(first.orderId())).hasSize(1);
            assertThat(reservations.findAllByOrderId(second.orderId())).hasSize(1);
        }
    }
}
