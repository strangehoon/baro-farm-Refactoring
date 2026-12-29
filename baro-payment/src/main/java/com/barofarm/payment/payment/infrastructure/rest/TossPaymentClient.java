package com.barofarm.payment.payment.infrastructure.rest;

import com.barofarm.exception.CustomException;
import com.barofarm.payment.payment.application.dto.request.TossPaymentConfirmCommand;
import com.barofarm.payment.payment.application.dto.request.TossPaymentRefundCommand;
import com.barofarm.payment.payment.config.TossPaymentProperties;
import com.barofarm.payment.payment.exception.PaymentErrorCode;
import com.barofarm.payment.payment.infrastructure.rest.dto.TossPaymentResponse;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.retry.RetryContext;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Retryable;
import org.springframework.retry.support.RetrySynchronizationManager;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Component
@Slf4j
public class TossPaymentClient {

    private static final String CONFIRM_URL = "https://api.tosspayments.com/v1/payments/confirm";
    private static final String QUERY_URL = "https://api.tosspayments.com/v1/payments/%s";
    private static final String CANCEL_URL  = "https://api.tosspayments.com/v1/payments/%s/cancel";

    private final RestTemplate restTemplate;
    private final TossPaymentProperties properties;

    public TossPaymentClient(RestTemplate restTemplate, TossPaymentProperties properties) {
        this.restTemplate = restTemplate;
        this.properties = properties;
    }

    @Retryable(
        retryFor = TossRetryableException.class,
        maxAttempts = 3,
        backoff = @Backoff(delay = 500, multiplier = 2)
    )
    public TossPaymentResponse confirmOrder(TossPaymentConfirmCommand command) {
        RetryContext context =
            RetrySynchronizationManager.getContext();
        try {
            return confirm(command);
        } catch (ResourceAccessException e) {
            if (context != null) {
                context.setAttribute("uncertain", true);
            }
            throw new TossRetryableException(e);
        } catch (CustomException e) {
            if (e.getErrorCode() == PaymentErrorCode.TOSS_PAYMENT_SERVER_ERROR) {
                if (context != null) {
                    context.setAttribute("uncertain", true);
                }
                throw new TossRetryableException(e);
            }
            if (context != null && Boolean.TRUE.equals(context.getAttribute("uncertain"))) {
                throw new TossPaymentUncertainException(e);
            }
            throw e;
        }
    }

    public TossPaymentResponse confirm(TossPaymentConfirmCommand command) {
        if (properties.getSecretKey() == null || properties.getSecretKey().isBlank()) {
            throw new CustomException(PaymentErrorCode.INVALID_SECRET_KEY);
        }
        log.info("Toss secret key (masked) for confirm: {}", maskSecret(properties.getSecretKey()));
        HttpHeaders headers = createHeaders();
        headers.set("Idempotency-Key", idempotencyKey("confirm", command.paymentKey()));

        Map<String, Object> body = new HashMap<>();
        body.put("paymentKey", command.paymentKey());
        body.put("orderId", command.orderId());
        body.put("amount", command.amount());

        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

        try {
            return restTemplate.postForObject(CONFIRM_URL, entity, TossPaymentResponse.class);
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().is5xxServerError()) {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_SERVER_ERROR);
            }
            throw new CustomException(approvalError(ex));
        }
    }

    // 같은 HTTP 상태에도 승인 거절과 처리 중인 요청이 섞여 있다.
    private PaymentErrorCode approvalError(HttpStatusCodeException exception) {
        JsonNode body;
        try {
            body = exception.getResponseBodyAs(JsonNode.class);
        } catch (RestClientException | IllegalStateException unreadable) {
            return PaymentErrorCode.TOSS_PAYMENT_CONFIRM_FAILED;
        }
        String code = body == null ? "" : body.path("code").asText();
        return switch (code) {
            case "REJECT_CARD_PAYMENT", "REJECT_CARD_COMPANY", "REJECT_ACCOUNT_PAYMENT",
                "INVALID_REJECT_CARD", "INVALID_STOPPED_CARD", "INVALID_CARD_EXPIRATION",
                "INVALID_CARD_LOST_OR_STOLEN", "EXCEED_MAX_PAYMENT_AMOUNT", "EXCEED_MAX_AMOUNT",
                "EXCEED_MAX_DAILY_PAYMENT_COUNT" -> PaymentErrorCode.TOSS_PAYMENT_REJECTED;
            case "ALREADY_PROCESSED_PAYMENT", "ALREADY_PROCESSING_REQUEST" -> PaymentErrorCode.TOSS_PAYMENT_CONFLICT;
            default -> PaymentErrorCode.TOSS_PAYMENT_CONFIRM_FAILED;
        };
    }

    public TossPaymentResponse refund(TossPaymentRefundCommand command) {
        if (properties.getSecretKey() == null || properties.getSecretKey().isBlank()) {
            throw new CustomException(PaymentErrorCode.INVALID_SECRET_KEY);
        }
        log.info("Toss secret key (masked) for refund: {}", maskSecret(properties.getSecretKey()));

        HttpHeaders headers = createHeaders();
        headers.set("Idempotency-Key", idempotencyKey("cancel", command.paymentKey()));

        Map<String, Object> body = new HashMap<>();
        body.put("cancelReason", command.cancelReason());

        String url = String.format(CANCEL_URL, command.paymentKey());
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

        try {
            return restTemplate.postForObject(url, entity, TossPaymentResponse.class);
        } catch (HttpStatusCodeException ex) {
            HttpStatusCode statusCode = ex.getStatusCode();
            String responseBody = ex.getResponseBodyAsString();

            // TODO: log 남기기 (선택)
            // log.error("Toss cancel failed. status={}, body={}", statusCode, responseBody, ex);

            int status = statusCode.value();
            if (status == 400) {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_INVALID_REQUEST);
            } else if (status == 401) {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_UNAUTHORIZED);
            } else if (status == 409) {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_CONFLICT);
            } else if (status >= 500) {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_SERVER_ERROR);
            } else {
                throw new CustomException(PaymentErrorCode.TOSS_PAYMENT_CANCEL_FAILED);
            }
        }
    }

    public TossPaymentResponse findPayment(String paymentKey) {
        HttpHeaders headers = createHeaders();
        return restTemplate.exchange(String.format(QUERY_URL, paymentKey), HttpMethod.GET,
            new HttpEntity<>(headers), TossPaymentResponse.class).getBody();
    }

    private String idempotencyKey(String operation, String paymentKey) {
        return UUID.nameUUIDFromBytes((operation + ":" + paymentKey).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private HttpHeaders createHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String auth = properties.getSecretKey() + ":";
        String encoded = Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8));
        headers.set(HttpHeaders.AUTHORIZATION, "Basic " + encoded);
        return headers;
    }

    private String maskSecret(String key) {
        if (key == null) {
            return "null";
        }
        String trimmed = key.trim();
        int len = trimmed.length();
        if (len <= 4) {
            return "***";
        }
        int prefixLen = Math.min(4, len);
        int suffixLen = Math.min(2, len - prefixLen);
        String prefix = trimmed.substring(0, prefixLen);
        String suffix = trimmed.substring(len - suffixLen);
        return prefix + "***" + suffix + "(len=" + len + ")";
    }
}
