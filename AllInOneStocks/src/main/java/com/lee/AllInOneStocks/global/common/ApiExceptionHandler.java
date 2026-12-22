package com.lee.AllInOneStocks.global.common;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    public record ErrorResponse(String code, String message) {}

    @ExceptionHandler({IllegalArgumentException.class, ArithmeticException.class,
            MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ErrorResponse> invalidRequest(Exception exception) {
        // Never echo request bodies, parser errors, credentials or provider responses.
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_REQUEST", "요청 값 또는 주문 조건이 올바르지 않습니다."));
    }

    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> busy(Exception exception) {
        return ResponseEntity.status(503).header("Retry-After", "1")
                .body(new ErrorResponse("ORDER_BUSY", "Retry with the same idempotency key"));
    }

    @ExceptionHandler(OrderRejectedException.class)
    public ResponseEntity<ErrorResponse> orderRejected() {
        return ResponseEntity.badRequest().body(new ErrorResponse("ORDER_REJECTED", "주문 조건을 충족하지 않습니다."));
    }

    @ExceptionHandler({DataAccessResourceFailureException.class,
            QueryTimeoutException.class,
            CannotCreateTransactionException.class})
    public ResponseEntity<ErrorResponse> unavailable() {
        return ResponseEntity.status(503).header("Retry-After", "1")
                .body(new ErrorResponse("SERVICE_UNAVAILABLE", "잠시 후 동일한 주문 키로 결과를 확인하세요."));
    }

    @ExceptionHandler(TransactionSystemException.class)
    public ResponseEntity<ErrorResponse> uncertain() {
        return ResponseEntity.status(503).header("Retry-After", "1")
                .body(new ErrorResponse("TRANSACTION_OUTCOME_UNKNOWN", "동일한 주문 키로 결과를 확인하세요."));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> forbidden(AccessDeniedException exception) {
        return ResponseEntity.status(403).body(new ErrorResponse("FORBIDDEN", "접근 권한이 없습니다."));
    }
}
