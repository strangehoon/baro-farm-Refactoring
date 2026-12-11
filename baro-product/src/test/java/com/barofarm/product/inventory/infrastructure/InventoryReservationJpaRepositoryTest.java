package com.barofarm.product.inventory.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.barofarm.product.inventory.domain.Inventory;
import com.barofarm.product.inventory.domain.InventoryReservation;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles("test")
@DataJpaTest(properties = {
    "spring.datasource.url=jdbc:tc:mysql:8.0:///baro_inventory_test",
    "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class InventoryReservationJpaRepositoryTest {
    @Autowired private InventoryReservationJpaRepository reservations;
    @Autowired private InventoryJpaRepository inventories;
    @Autowired private EntityManager entityManager;

    @Test
    @DisplayName("같은 재고를 여러 주문이 예약해도 해당 주문의 예약만 조회된다")
    void findsReservationsByOrder() {
        UUID order = UUID.randomUUID();
        Inventory inventory = inventories.saveAndFlush(Inventory.of(UUID.randomUUID(), 10L, 1));
        InventoryReservation first = reserve(order, inventory);
        InventoryReservation second = reserve(order, inventories.saveAndFlush(Inventory.of(UUID.randomUUID(), 10L, 1)));
        reserve(UUID.randomUUID(), inventory);
        entityManager.clear();

        assertThat(reservations.findAllByOrderId(order)).extracting(InventoryReservation::getId)
            .containsExactlyInAnyOrder(first.getId(), second.getId());
        UUID missing = UUID.randomUUID();
        assertThat(reservations.findAllByOrderId(missing)).isEmpty();
        assertThat(reservations.existsByOrderId(order)).isTrue();
        assertThat(reservations.existsByOrderId(missing)).isFalse();
    }

    @Test
    @DisplayName("동일 주문에서 같은 재고를 두 번 예약하면 DB가 거절한다")
    void rejectsDuplicateReservation() {
        Inventory inventory = inventories.saveAndFlush(Inventory.of(UUID.randomUUID(), 10L, 1));
        UUID order = UUID.randomUUID();
        reserve(order, inventory);
        assertThatThrownBy(() -> reserve(order, inventory)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private InventoryReservation reserve(UUID order, Inventory inventory) {
        InventoryReservation reservation = InventoryReservation.of(order, 1L);
        reservation.assignInventory(inventory);
        return reservations.saveAndFlush(reservation);
    }
}
