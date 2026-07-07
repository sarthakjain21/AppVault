package com.wallet.common.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * Central error catalogue: stable machine-readable codes + HTTP mapping.
 * Clients switch on `code`, not on the human-readable message.
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {
    // auth
    INVALID_CREDENTIALS("AUTH_001", HttpStatus.UNAUTHORIZED),
    TOKEN_EXPIRED("AUTH_002", HttpStatus.UNAUTHORIZED),
    TOKEN_INVALID("AUTH_003", HttpStatus.UNAUTHORIZED),
    EMAIL_ALREADY_REGISTERED("AUTH_004", HttpStatus.CONFLICT),
    EMAIL_NOT_VERIFIED("AUTH_005", HttpStatus.FORBIDDEN),
    ACCOUNT_LOCKED("AUTH_006", HttpStatus.TOO_MANY_REQUESTS),
    ACCESS_DENIED("AUTH_007", HttpStatus.FORBIDDEN),

    // wallet
    WALLET_NOT_FOUND("WALLET_001", HttpStatus.NOT_FOUND),
    INSUFFICIENT_BALANCE("WALLET_002", HttpStatus.UNPROCESSABLE_ENTITY),
    WALLET_NOT_ACTIVE("WALLET_003", HttpStatus.UNPROCESSABLE_ENTITY),
    SAME_WALLET_TRANSFER("WALLET_004", HttpStatus.BAD_REQUEST),
    CURRENCY_MISMATCH("WALLET_005", HttpStatus.UNPROCESSABLE_ENTITY),
    WALLET_ALREADY_EXISTS("WALLET_006", HttpStatus.CONFLICT),

    // transaction / payments
    DUPLICATE_REQUEST("TXN_001", HttpStatus.CONFLICT),
    IDEMPOTENCY_KEY_REQUIRED("TXN_002", HttpStatus.BAD_REQUEST),
    PAYMENT_NOT_FOUND("PAY_001", HttpStatus.NOT_FOUND),

    // generic
    RESOURCE_NOT_FOUND("GEN_001", HttpStatus.NOT_FOUND),
    VALIDATION_ERROR("GEN_002", HttpStatus.BAD_REQUEST),
    RATE_LIMIT_EXCEEDED("GEN_003", HttpStatus.TOO_MANY_REQUESTS),
    CONFLICT("GEN_004", HttpStatus.CONFLICT),
    INTERNAL_ERROR("GEN_500", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final HttpStatus status;
}
