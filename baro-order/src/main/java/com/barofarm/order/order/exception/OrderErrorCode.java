package com.barofarm.order.order.exception;

import com.barofarm.exception.BaseErrorCode;
import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum OrderErrorCode implements BaseErrorCode {

    ORDER_REQUEST_CONFLICT(HttpStatus.CONFLICT, "같은 주문 요청 키에 다른 주문 정보가 전달되었습니다."),
    OUT_OF_STOCK(HttpStatus.CONFLICT, "재고가 부족합니다."),
    PRODUCT_NOT_FOUND(HttpStatus.NOT_FOUND, "상품을 찾을 수 없습니다."),
    INVENTORY_NOT_FOUND(HttpStatus.NOT_FOUND, "해당 상품의 재고 정보가 존재하지 않습니다."),
    INVENTORY_SERVICE_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "재고 서비스 호출에 실패했습니다."),
    OUTBOX_SERIALIZATION_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "주문 이벤트 직렬화에 실패했습니다."),
    ORDER_ACCESS_DENIED(HttpStatus.FORBIDDEN, "해당 주문에 대한 접근 권한이 없습니다."),
    ORDER_NOT_FOUND(HttpStatus.NOT_FOUND, "존재하지 않는 주문 정보입니다."),
    ORDER_NOT_AWAITING_PAYMENT(HttpStatus.CONFLICT, "현재 주문 상태에서는 결제를 시작할 수 없습니다."),
    ORDER_NOT_CANCELABLE_STATUS(HttpStatus.CONFLICT, "현재 주문 상태에서는 취소할 수 없습니다."),
    ORDER_ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "존재하지 않는 주문 상품 정보입니다.");

    private final HttpStatus status;
    private final String message;

    OrderErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    @Override
    public HttpStatus getStatus() {
        return status;
    }

    @Override
    public String getMessage() {
        return message;
    }
}
