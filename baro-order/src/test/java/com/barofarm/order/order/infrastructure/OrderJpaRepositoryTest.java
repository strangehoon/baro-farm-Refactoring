package com.barofarm.order.order.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.barofarm.order.order.application.dto.request.OrderCreateCommand;
import com.barofarm.order.order.domain.Order;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest(properties = "spring.datasource.url=jdbc:tc:mysql:8.0:///baro_order_repository_test")
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OrderJpaRepositoryTest {
    @Autowired private OrderJpaRepository orders;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    private final UUID buyer = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();

    private Order save(UUID userId, UUID requestKey) {
        OrderCreateCommand command = new OrderCreateCommand("구매자", "01012345678", "buyer@example.com",
            "12345", "서울", "101호", null, List.of());
        Order order = Order.of(userId, command);
        order.identifyRequest(requestKey, "test-hash");
        return orders.saveAndFlush(order);
    }

    @Nested
    @DisplayName("사용자별 주문 조회와 요청 키")
    class Lookup {
        @Test
        @DisplayName("같은 요청 키를 사용자별로 구분하고 존재하지 않는 조합은 빈 결과를 반환한다")
        void scopeByBuyer() {
            UUID other = UUID.randomUUID();
            Order first = save(buyer, key);
            Order second = save(other, key);
            entities.clear();

            assertThat(orders.findByUserIdAndRequestKey(buyer, key)).get().extracting(Order::getId)
                .isEqualTo(first.getId());
            assertThat(orders.findByUserIdAndRequestKey(other, key)).get().extracting(Order::getId)
                .isEqualTo(second.getId());
            assertThat(orders.findByUserIdAndRequestKey(buyer, UUID.randomUUID())).isEmpty();
        }

        @Test
        @DisplayName("동일 사용자와 요청 키의 두 번째 저장은 DB 유일 제약이 거절한다")
        void duplicateKey() {
            save(buyer, key);
            assertThatThrownBy(() -> save(buyer, key)).isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("자기 주문만 최신순으로 페이지를 나눠 조회한다")
        void pageByCreatedTime() {
            Order older = save(buyer, key);
            Order newer = save(buyer, UUID.randomUUID());
            save(UUID.randomUUID(), UUID.randomUUID());
            jdbc.update("update orders set created_at = '2000-01-01' where id = uuid_to_bin(?)",
                older.getId().toString());
            entities.clear();

            Page<Order> first = orders.findByUserIdOrderByCreatedAtDesc(buyer, PageRequest.of(0, 1));
            Page<Order> second = orders.findByUserIdOrderByCreatedAtDesc(buyer, PageRequest.of(1, 1));

            assertThat(first.getTotalElements()).isEqualTo(2);
            assertThat(first.getContent()).extracting(Order::getId).containsExactly(newer.getId());
            assertThat(second.getContent()).extracting(Order::getId).containsExactly(older.getId());
        }
    }
}
