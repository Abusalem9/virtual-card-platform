package com.nium.virtualcard.common.exception;

/** A request that passed syntactic validation but violates a rule checked in the application layer. */
public class InvalidRequestException extends ApiException {
    public InvalidRequestException(String message) {
        super(ErrorCode.INVALID_REQUEST, message);
    }
}
