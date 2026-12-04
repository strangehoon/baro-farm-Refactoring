package com.barofarm.product.inventory.infrastructure.kafka.producer.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.test.util.ReflectionTestUtils;

class InventoryKafkaProducerConfigTest {

    @Test
    void retryTopicProducerUsesJsonSerializerForEventObjects() {
        InventoryKafkaProducerConfig config = new InventoryKafkaProducerConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");

        ProducerFactory<Object, Object> producerFactory = config.retryTopicProducerFactory();

        assertThat(producerFactory.getConfigurationProperties())
            .containsEntry(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class)
            .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
    }

    @Test
    void outboxProducerKeepsStringSerializerForSerializedJsonPayloads() {
        InventoryKafkaProducerConfig config = new InventoryKafkaProducerConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");

        ProducerFactory<String, String> producerFactory = config.inventoryConfirmedEventProducerFactory();

        assertThat(producerFactory.getConfigurationProperties())
            .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    }
}
