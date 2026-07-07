package com.wallet.common.exception;

import lombok.Getter;

/**
 * Single exception type for all domain rule violations.
 * The ErrorCode carries the HTTP status; the handler maps it uniformly.
 */
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, errorCode.name());
    }
}
