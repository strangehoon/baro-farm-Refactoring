package com.barofarm.product.inventory.infrastructure.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.barofarm.exception.CustomException;
import com.barofarm.product.inventory.application.InventoryFacadeService;
import com.barofarm.product.inventory.application.InventoryService;
import com.barofarm.product.inventory.domain.InventoryOutboxEvent;
import com.barofarm.product.inventory.domain.InventoryOutboxEventRepository;
import com.barofarm.product.inventory.exception.InventoryErrorCode;
import com.barofarm.product.inventory.infrastructure.kafka.consumer.dto.PaymentConfirmedEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;

class PaymentConfirmedConsumerTransactionTest {

    @Test
    @DisplayName("재고 확정 충돌이 반복되면 예약과 Outbox를 유지하고 예외를 Kafka로 전달한다")
    void exhaustedConflictsPropagateWithoutCancelingOrPublishing() {
        try (AnnotationConfigApplicationContext context =
                 new AnnotationConfigApplicationContext(TestConfiguration.class)) {
            InventoryService inventoryService = context.getBean(InventoryService.class);
            PaymentConfirmedConsumer consumer = context.getBean(PaymentConfirmedConsumer.class);
            PaymentConfirmedEvent event = new PaymentConfirmedEvent(UUID.randomUUID(), 100L);
            doThrow(new ObjectOptimisticLockingFailureException("inventory conflict", null))
                .when(inventoryService).confirmInventory(any());

            assertThatThrownBy(() -> consumer.handle(event))
                .isInstanceOfSatisfying(CustomException.class, exception ->
                    assertThat(exception.getErrorCode()).isEqualTo(InventoryErrorCode.RESERVATION_RETRY_EXCEEDED));

            verify(inventoryService, times(3)).confirmInventory(any());
            verify(inventoryService, never()).cancelInventory(any());
            verifyNoInteractions(context.getBean(InventoryOutboxEventRepository.class));
        }
    }

    @Test
    void inventoryFailureSavesFailureEventAndCommitsConsumerTransaction() {
        try (AnnotationConfigApplicationContext context =
                 new AnnotationConfigApplicationContext(TestConfiguration.class)) {
            InventoryService inventoryService = context.getBean(InventoryService.class);
            InventoryOutboxEventRepository outboxRepository =
                context.getBean(InventoryOutboxEventRepository.class);
            PaymentConfirmedConsumer consumer = context.getBean(PaymentConfirmedConsumer.class);

            doThrow(new CustomException(InventoryErrorCode.INVENTORY_RESERVATION_NOT_FOUND))
                .when(inventoryService).confirmInventory(any());

            consumer.handle(new PaymentConfirmedEvent(UUID.randomUUID(), 100L));

            ArgumentCaptor<InventoryOutboxEvent> eventCaptor = ArgumentCaptor.forClass(InventoryOutboxEvent.class);
            verify(outboxRepository).save(eventCaptor.capture());
            verify(inventoryService).cancelInventory(any());
            assertThat(eventCaptor.getValue().getTopic()).isEqualTo("inventory-confirmed-fail");
        }
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfiguration {

        @Bean
        InventoryService inventoryService() {
            return mock(InventoryService.class);
        }

        @Bean
        InventoryOutboxEventRepository inventoryOutboxEventRepository() {
            return mock(InventoryOutboxEventRepository.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        RecordingTransactionManager transactionManager() {
            return new RecordingTransactionManager();
        }

        @Bean
        InventoryFacadeService inventoryFacadeService(InventoryService inventoryService) {
            return new InventoryFacadeService(inventoryService);
        }

        @Bean
        PaymentConfirmedConsumer paymentConfirmedConsumer(
            InventoryFacadeService inventoryFacadeService,
            ObjectMapper objectMapper,
            InventoryOutboxEventRepository inventoryOutboxEventRepository
        ) {
            return new PaymentConfirmedConsumer(
                inventoryFacadeService,
                objectMapper,
                inventoryOutboxEventRepository
            );
        }
    }

    static class RecordingTransactionManager extends AbstractPlatformTransactionManager {

        private final ThreadLocal<TestTransaction> current = new ThreadLocal<>();

        @Override
        protected Object doGetTransaction() {
            TestTransaction transaction = current.get();
            return transaction == null ? new TestTransaction() : transaction;
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return ((TestTransaction) transaction).active;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            TestTransaction testTransaction = (TestTransaction) transaction;
            testTransaction.active = true;
            current.set(testTransaction);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            ((TestTransaction) status.getTransaction()).active = false;
            current.remove();
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
            ((TestTransaction) status.getTransaction()).rollbackOnly = true;
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            current.remove();
        }
    }

    static class TestTransaction implements SmartTransactionObject {
        private boolean active;
        private boolean rollbackOnly;

        @Override
        public boolean isRollbackOnly() {
            return rollbackOnly;
        }

        @Override
        public void flush() {
        }
    }
}
