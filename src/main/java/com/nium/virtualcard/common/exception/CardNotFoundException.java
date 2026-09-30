package com.nium.virtualcard.common.exception;

public class CardNotFoundException extends ApiException {
    public CardNotFoundException(Long cardId) {
        super(ErrorCode.CARD_NOT_FOUND, "Card not found: " + cardId);
    }
}
