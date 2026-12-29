package com.barofarm.payment.payment.infrastructure;

import com.barofarm.payment.payment.domain.PaymentOutboxEvent;
import com.barofarm.payment.payment.domain.PaymentOutboxEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PaymentOutboxEventRepositoryAdapter implements PaymentOutboxEventRepository {

    private final PaymentOutboxEventJpaRepository paymentOutboxEventJpaRepository;

    @Override
    public PaymentOutboxEvent save(PaymentOutboxEvent paymentOutboxEvent) {
        return paymentOutboxEventJpaRepository.save(paymentOutboxEvent);
    }
}
