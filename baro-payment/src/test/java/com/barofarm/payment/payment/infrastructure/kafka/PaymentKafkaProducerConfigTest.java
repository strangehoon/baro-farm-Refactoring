package com.barofarm.payment.payment.infrastructure.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.serializer.JsonSerializer;

class PaymentKafkaProducerConfigTest {

    @Test
    @DisplayName("재시도 토픽은 이벤트 객체를 JSON으로, 아웃박스는 이미 만든 JSON 문자열을 그대로 발행한다")
    void useSeparateSerializersForRetryAndOutbox() {
        new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withUserConfiguration(PaymentKafkaProducerConfig.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                KafkaTemplate<?, ?> retry = context.getBean("defaultRetryTopicKafkaTemplate", KafkaTemplate.class);
                KafkaTemplate<?, ?> outbox = context.getBean("kafkaTemplate", KafkaTemplate.class);
                assertThat(retry.getProducerFactory().getConfigurationProperties())
                    .containsEntry(ProducerConfig.RETRIES_CONFIG, 3)
                    .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
                assertThat(outbox.getProducerFactory().getConfigurationProperties())
                    .containsEntry(ProducerConfig.RETRIES_CONFIG, 3)
                    .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            });
    }
}
