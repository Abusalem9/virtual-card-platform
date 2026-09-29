package com.nium.virtualcard.common.exception;

/** Base of every deliberate, client-facing failure. The handler turns it into an ApiError using its code. */
public abstract class ApiException extends RuntimeException {
    private final ErrorCode errorCode;

    protected ApiException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
