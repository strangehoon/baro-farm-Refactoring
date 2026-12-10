package com.barofarm.order.order.infrastructure.kafka.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.barofarm.order.order.domain.OrderOutboxEvent;
import com.barofarm.order.order.domain.OrderOutboxStatus;
import com.barofarm.order.order.infrastructure.OrderOutboxEventJpaRepository;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest(properties = "spring.datasource.url=jdbc:tc:mysql:8.0:///baro_order_outbox_test")
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class OrderOutboxPublisherTest {
    @Autowired private OrderOutboxEventJpaRepository events;
    @MockitoBean private KafkaTemplate<String, String> kafka;

    @Test
    @DisplayName("발송 실패 시 대기를 유지하고 재시도 성공 후에는 다시 보내지 않는다")
    void retryPendingUntilAcknowledged() {
        var publisher = new OrderOutboxPublisher(events, kafka);
        var event = events.save(OrderOutboxEvent.pending("ORDER", "1", "topic", "1", "{}"));
        when(kafka.send("topic", "1", "{}"))
            .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("send failed")))
            .thenReturn(CompletableFuture.completedFuture(null));

        try {
            publisher.publishOrderEvents();
            assertThat(events.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(OrderOutboxStatus.PENDING);

            publisher.publishOrderEvents();
            assertThat(events.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(OrderOutboxStatus.SENT);

            publisher.publishOrderEvents();
            verify(kafka, times(2)).send("topic", "1", "{}");
        } finally {
            events.deleteById(event.getId());
        }
    }
}
