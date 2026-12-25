package com.barofarm.product.inventory.infrastructure.kafka.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.barofarm.product.inventory.domain.InventoryOutboxEvent;
import com.barofarm.product.inventory.domain.InventoryOutboxStatus;
import com.barofarm.product.inventory.infrastructure.InventoryOutboxEventJpaRepository;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest(properties = "spring.datasource.url=jdbc:tc:mysql:8.0:///baro_product_outbox_test")
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class InventoryOutboxPublisherTest {
    @Autowired private InventoryOutboxEventJpaRepository events;
    @MockitoBean private KafkaTemplate<String, String> kafka;

    @Test
    @DisplayName("발송 실패 시 대기를 유지하고 재시도 성공 후에는 다시 보내지 않는다")
    void retryPendingUntilAcknowledged() {
        var publisher = new InventoryOutboxPublisher(events, kafka, Runnable::run);
        var event = events.save(InventoryOutboxEvent.pending("INVENTORY", "1", "topic", "1", "{}"));
        when(kafka.send("topic", "1", "{}"))
            .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("send failed")))
            .thenReturn(CompletableFuture.completedFuture(null));

        try {
            publisher.publishInventoryEvents();
            assertThat(events.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(InventoryOutboxStatus.PENDING);

            publisher.publishInventoryEvents();
            assertThat(events.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(InventoryOutboxStatus.SENT);

            publisher.publishInventoryEvents();
            verify(kafka, times(2)).send("topic", "1", "{}");
        } finally {
            events.deleteById(event.getId());
        }
    }

    @Test
    @DisplayName("첫 ACK 전에 다음 건을 보내고 완료 콜백이 저장될 때까지 같은 배치를 다시 읽지 않는다")
    void publishWhileAcknowledgmentIsPending() {
        var callbacks = new ArrayDeque<Runnable>();
        var publisher = new InventoryOutboxPublisher(events, kafka, callbacks::add);
        var first = events.save(InventoryOutboxEvent.pending("INVENTORY", "1", "topic", "1", "{}"));
        var second = events.save(InventoryOutboxEvent.pending("INVENTORY", "2", "topic", "2", "{}"));
        var firstAck = new CompletableFuture<SendResult<String, String>>();
        when(kafka.send("topic", "1", "{}")).thenReturn(firstAck);
        when(kafka.send("topic", "2", "{}")).thenReturn(CompletableFuture.completedFuture(null));

        try {
            publisher.publishInventoryEvents();
            verify(kafka).send("topic", "2", "{}");
            callbacks.remove().run();
            assertThat(events.findById(first.getId()).orElseThrow().getStatus()).isEqualTo(InventoryOutboxStatus.PENDING);
            assertThat(events.findById(second.getId()).orElseThrow().getStatus()).isEqualTo(InventoryOutboxStatus.SENT);

            firstAck.complete(null);
            publisher.publishInventoryEvents();
            verify(kafka).send("topic", "1", "{}");
            callbacks.remove().run();
            assertThat(events.findById(first.getId()).orElseThrow().getStatus()).isEqualTo(InventoryOutboxStatus.SENT);
        } finally {
            events.deleteById(first.getId());
            events.deleteById(second.getId());
        }
    }
}
