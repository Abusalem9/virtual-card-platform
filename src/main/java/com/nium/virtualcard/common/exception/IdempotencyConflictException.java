package com.nium.virtualcard.common.exception;

public class IdempotencyConflictException extends ApiException {
    public IdempotencyConflictException() {
        super(ErrorCode.IDEMPOTENCY_KEY_REUSED, "Idempotency key was already used with a different request");
    }
}
