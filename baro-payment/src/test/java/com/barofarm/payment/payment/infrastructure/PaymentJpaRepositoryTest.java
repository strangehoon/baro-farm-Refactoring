package com.barofarm.payment.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.barofarm.payment.config.PaymentPersistenceConfig;
import com.barofarm.payment.payment.domain.Payment;
import com.barofarm.payment.payment.domain.PaymentStatus;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest(properties = "spring.datasource.url=jdbc:tc:mysql:8.0:///baro_payment_repository_test")
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(PaymentPersistenceConfig.class)
class PaymentJpaRepositoryTest {
    @Autowired private PaymentJpaRepository payments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entities;
    private final UUID buyer = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();

    @Nested
    @DisplayName("결제 복구 대상 조회와 중복 방지")
    class Recovery {
        @Test
        @DisplayName("기준 시각보다 오래된 PENDING만 오래된 순서로 조회한다")
        void stalePayments() {
            LocalDateTime cutoff = LocalDateTime.of(2026, 1, 2, 12, 0);
            saveAt("recent", cutoff.plusSeconds(1), PaymentStatus.PENDING);
            saveAt("boundary", cutoff, PaymentStatus.PENDING);
            saveAt("second", cutoff.minusMinutes(1), PaymentStatus.PENDING);
            saveAt("first", cutoff.minusMinutes(2), PaymentStatus.PENDING);
            saveAt("failed", cutoff.minusDays(1), PaymentStatus.FAILED);
            entities.clear();

            assertThat(payments.findTop100ByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(PaymentStatus.PENDING, cutoff))
                .extracting(Payment::getPaymentKey).containsExactly("first", "second");
            assertThat(payments.findByPaymentKey("unknown")).isEmpty();
        }

        private void saveAt(String key, LocalDateTime time, PaymentStatus status) {
            Payment payment = Payment.pending(buyer, key, UUID.randomUUID(), 3000L);
            if (status == PaymentStatus.FAILED) {
                payment.fail("승인 거절");
            }
            payments.saveAndFlush(payment);
            jdbc.update("update payment set created_at = ? where payment_key = ?", time, key);
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName("결제 키와 주문 ID 각각에 DB 유일 제약을 적용한다")
        void duplicateIdentifiers(boolean duplicatePaymentKey) {
            payments.saveAndFlush(Payment.pending(buyer, "first", orderId, 3000L));
            Payment duplicate = duplicatePaymentKey
                ? Payment.pending(buyer, "first", UUID.randomUUID(), 3000L)
                : Payment.pending(buyer, "other", orderId, 3000L);

            assertThatThrownBy(() -> payments.saveAndFlush(duplicate)).isInstanceOf(DataIntegrityViolationException.class);
        }
    }
}
