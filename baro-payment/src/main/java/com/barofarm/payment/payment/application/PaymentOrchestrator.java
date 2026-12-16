package com.barofarm.payment.payment.application;

import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.CustomException;
import com.barofarm.payment.payment.application.dto.request.TossPaymentConfirmCommand;
import com.barofarm.payment.payment.application.dto.response.TossPaymentConfirmInfo;
import com.barofarm.payment.payment.domain.Payment;
import com.barofarm.payment.payment.domain.PaymentRepository;
import com.barofarm.payment.payment.domain.PaymentStatus;
import com.barofarm.payment.payment.exception.PaymentErrorCode;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentClient;
import com.barofarm.payment.payment.infrastructure.rest.TossPaymentUncertainException;
import com.barofarm.payment.payment.infrastructure.rest.dto.TossPaymentResponse;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
        Payment existing = transactions.findPayment(command.paymentKey());
        if (existing != null) {
            if (!userId.equals(existing.getUserId()) || !orderId.equals(existing.getOrderId())
                || !existing.getAmount().equals(command.amount())) {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_CONFLICT);
            }
            return ResponseDto.ok(TossPaymentConfirmInfo.from(existing));
        }

        // 해당 주문에 기존 결제가 있는지 검사합니다. 이미 있으면 충돌 오류를 냅니다.
        validateOrderCanBePaid(orderId);

        // 결제를 PENDING으로 저장합니다.
        preparePayment(userId, orderId, command);

        // 토스에 승인 요청을 보냅니다.
        TossPaymentResponse response;
        try {
            response = client.confirmOrder(command);
        }
        // 응답을 못 받아서 승인됐는지 모르는 상황이면, 토스에 조회해 상태를 맞춥니다.
        catch (TossPaymentUncertainException exception) {
            return reconcile(command.paymentKey());
        }
        // 명확한 승인 실패는 FAILED로 저장한 뒤 오류를 반환합니다.
        catch (CustomException exception) {
            // 토스가 충돌 응답을 보낸 경우
            if (isConflict(exception)) {
                return reconcile(command.paymentKey());
            }
            transactions.finishPending(command.paymentKey(), PaymentStatus.FAILED, exception.getMessage());
            throw exception;
        }
        return applyConfirmation(command.paymentKey(), response);
    }

    private void preparePayment(UUID userId, UUID orderId, TossPaymentConfirmCommand command) {
        transactions.prepareOrderPayment(userId, command.paymentKey(), orderId, command.amount());
    }

    private void validateOrderCanBePaid(UUID orderId) {
        if (paymentRepository.findByOrderId(orderId).isPresent()) {
            throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_CONFLICT);
        }
    }

    private ResponseDto<TossPaymentConfirmInfo> applyConfirmation(String paymentKey, TossPaymentResponse response) {
        if (isDone(response)) {
            try {
                return transactions.confirmOrderPayment(paymentKey, response);
            } catch (RuntimeException exception) {
                log.warn("Payment completion deferred. paymentKey={}", paymentKey, exception);
            }
        }
        return current(paymentKey);
    }

    private boolean isConflict(CustomException exception) {
        return exception.getErrorCode() == PaymentErrorCode.TOSS_PAYMENT_CONFLICT;
    }

    private boolean isDone(TossPaymentResponse response) {
        return response != null && "DONE".equals(response.status());
    }

    private ResponseDto<TossPaymentConfirmInfo> reconcile(String key) {
        try {
            TossPaymentResponse found = client.findPayment(key);
            if (isDone(found)) {
                return transactions.confirmOrderPayment(key, found);
            }
        } catch (RuntimeException exception) {
            log.warn("Payment result lookup deferred. paymentKey={}", key, exception);
        }
        return current(key);
    }

    private ResponseDto<TossPaymentConfirmInfo> current(String key) {
        return ResponseDto.ok(TossPaymentConfirmInfo.from(transactions.findPayment(key)));
    }
}
