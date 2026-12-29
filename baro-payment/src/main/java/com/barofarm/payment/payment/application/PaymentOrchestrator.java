package com.barofarm.payment.payment.application;

import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.CustomException;
import com.barofarm.payment.payment.application.dto.request.TossPaymentConfirmCommand;
import com.barofarm.payment.payment.application.dto.response.TossPaymentConfirmInfo;
import com.barofarm.payment.payment.domain.Payment;
import com.barofarm.payment.payment.domain.PaymentRepository;
import com.barofarm.payment.payment.exception.PaymentErrorCode;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentClient;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentUncertainException;
import com.barofarm.payment.payment.infrastructure.rest.dto.TossPaymentResponse;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class PaymentOrchestrator {
    private final PaymentRepository paymentRepository;
    private final PaymentTransactionService transactions;
    private final TossPaymentClient client;

    public ResponseDto<TossPaymentConfirmInfo> confirmPayment(UUID userId, TossPaymentConfirmCommand command) {

        UUID orderId = UUID.fromString(command.orderId());
        Payment existing = paymentRepository.findByOrderId(orderId).orElse(null);
        if (existing != null) {
            return existingResult(existing, userId, command);
        }

        try {
            transactions.prepareOrderPayment(userId, command.paymentKey(), orderId, command.amount());
        } catch (DataIntegrityViolationException insertFailure) {
            // 동시 요청이 먼저 저장했다면 롤백 후 해당 결제를 다시 조회한다.
            Payment concurrent = paymentRepository.findByOrderId(orderId).orElse(null);
            if (concurrent != null) {
                return existingResult(concurrent, userId, command);
            }
            if (paymentRepository.findByPaymentKey(command.paymentKey()).isPresent()) {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_CONFLICT);
            }
            throw insertFailure;
        }

        // 토스에 승인 요청을 보냅니다.
        TossPaymentResponse response;
        try {
            response = client.confirmOrder(command);
        }
        // 응답을 못 받아서 승인됐는지 모르는 상황이면, 토스에 조회해 상태를 맞춥니다.
        catch (TossPaymentUncertainException exception) {
            return reconcile(command.paymentKey());
        }
        // 승인 거절이 확정된 경우에만 주문과 재고를 정리한다.
        catch (CustomException exception) {
            if (exception.getErrorCode() == PaymentErrorCode.TOSS_PAYMENT_REJECTED) {
                return transactions.rejectPending(command.paymentKey(), exception.getMessage());
            }
            return reconcile(command.paymentKey());
        }
        return applyConfirmation(command.paymentKey(), response);
    }

    private ResponseDto<TossPaymentConfirmInfo> existingResult(
        Payment existing, UUID userId, TossPaymentConfirmCommand command
    ) {
        if (!existing.getUserId().equals(userId) || !existing.getPaymentKey().equals(command.paymentKey())
            || !existing.getAmount().equals(command.amount())) {
            throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_CONFLICT);
        }
        return ResponseDto.ok(TossPaymentConfirmInfo.from(existing));
    }

    private ResponseDto<TossPaymentConfirmInfo> applyConfirmation(String paymentKey, TossPaymentResponse response) {
        if (response != null) {
            try {
                return transactions.applyResult(paymentKey, response);
            } catch (RuntimeException exception) {
                log.warn("Payment completion deferred. paymentKey={}", paymentKey, exception);
            }
        }
        return current(paymentKey);
    }

    private ResponseDto<TossPaymentConfirmInfo> reconcile(String key) {
        try {
            return applyConfirmation(key, client.findPayment(key));
        } catch (RuntimeException exception) {
            log.warn("Payment result lookup deferred. paymentKey={}", key, exception);
        }
        return current(key);
    }

    private ResponseDto<TossPaymentConfirmInfo> current(String key) {
        return ResponseDto.ok(TossPaymentConfirmInfo.from(transactions.findPayment(key)));
    }
}
