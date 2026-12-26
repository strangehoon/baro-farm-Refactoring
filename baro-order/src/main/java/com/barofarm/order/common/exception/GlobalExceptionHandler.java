package com.barofarm.order.common.exception;

import com.barofarm.dto.ResponseDto;
import com.barofarm.exception.BaseExceptionHandler;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler extends BaseExceptionHandler {
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ResponseDto<Void>> handleMissingHeader(MissingRequestHeaderException e) {
        String message = "필수 요청 헤더가 누락되었습니다: " + e.getHeaderName();
        return ResponseEntity.badRequest().body(ResponseDto.error(HttpStatus.BAD_REQUEST, message));
    }
}
