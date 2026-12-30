package com.barofarm.payment.payment.domain;

public interface PaymentOutboxEventRepository {

    PaymentOutboxEvent save(PaymentOutboxEvent paymentOutboxEvent);
}
