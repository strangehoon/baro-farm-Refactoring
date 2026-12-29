package com.barofarm.payment.payment.application;

import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.CustomException;
import com.barofarm.payment.payment.application.dto.response.TossPaymentConfirmInfo;
import com.barofarm.payment.payment.domain.Payment;
import com.barofarm.payment.payment.domain.PaymentOutboxEvent;
import com.barofarm.payment.payment.domain.PaymentOutboxEventRepository;
import com.barofarm.payment.payment.domain.PaymentRepository;
import com.barofarm.payment.payment.domain.PaymentStatus;
import com.barofarm.payment.payment.exception.PaymentErrorCode;
import com.barofarm.payment.payment.infrastructure.kafka.producer.dto.PaymentConfirmedEvent;
import com.barofarm.payment.payment.infrastructure.kafka.producer.dto.PaymentFailedEvent;
import com.barofarm.payment.payment.infrastructure.rest.dto.TossPaymentResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaymentTransactionService {
    @org.springframework.beans.factory.annotation.Value("${payment.recovery.age-seconds:300}")
    private long recoveryAgeSeconds = 300;
    private final PaymentRepository paymentRepository;
    private final PaymentOutboxEventRepository outboxRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public Payment prepareOrderPayment(UUID userId, String paymentKey, UUID orderId, Long amount) {
        return paymentRepository.save(Payment.pending(userId, paymentKey, orderId, amount));
    }

    @Transactional(readOnly = true)
    public Payment findPayment(String paymentKey) {
        return paymentRepository.findByPaymentKey(paymentKey).orElse(null);
    }

    @Transactional(readOnly = true)
    public List<Payment> findStalePending() {
        return paymentRepository.findPendingCreatedBefore(LocalDateTime.now().minusSeconds(recoveryAgeSeconds));
    }

    @Transactional
    public ResponseDto<TossPaymentConfirmInfo> rejectPending(String key, String reason) {
        Payment payment = paymentRepository.findByPaymentKeyForUpdate(key).orElseThrow();
        if (payment.getStatus() == PaymentStatus.PENDING) {
            failAndEnqueue(payment, reason);
        }
        return ResponseDto.ok(TossPaymentConfirmInfo.from(payment));
    }

    // 승인 응답, 즉시 재조회, 스케줄러 복구가 같은 상태 전이 규칙을 사용한다.
    @Transactional
    public ResponseDto<TossPaymentConfirmInfo> applyResult(String key, TossPaymentResponse response) {
        Payment payment = paymentRepository.findByPaymentKeyForUpdate(key).orElseThrow();
        if (payment.getStatus() != PaymentStatus.PENDING || !payment.matches(response)) {
            return ResponseDto.ok(TossPaymentConfirmInfo.from(payment));
        }
        if ("DONE".equals(response.status())) {
            payment.confirm(response);
            enqueue(payment, "payment-confirmed", new PaymentConfirmedEvent(payment.getOrderId(), payment.getAmount()));
        } else if ("ABORTED".equals(response.status()) || "EXPIRED".equals(response.status())) {
            failAndEnqueue(payment, response.status());
        } else if ("CANCELED".equals(response.status())) {
            payment.refund();
        }
        return ResponseDto.ok(TossPaymentConfirmInfo.from(payment));
    }

    private void failAndEnqueue(Payment payment, String reason) {
        payment.fail(reason);
        enqueue(payment, "payment-failed",
            new PaymentFailedEvent(payment.getOrderId(), payment.getUserId(), payment.getAmount()));
    }

    private void enqueue(Payment payment, String topic, Object event) {
        try {
            outboxRepository.save(PaymentOutboxEvent.pending("PAYMENT", payment.getId().toString(),
                topic, payment.getOrderId().toString(), objectMapper.writeValueAsString(event)));
        } catch (JsonProcessingException e) {
            throw new CustomException(PaymentErrorCode.OUTBOX_SERIALIZATION_FAILED);
        }
    }

}
