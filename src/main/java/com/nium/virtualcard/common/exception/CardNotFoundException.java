package com.nium.virtualcard.common.exception;

import java.util.UUID;

public class CardNotFoundException extends ApiException {
    public CardNotFoundException(UUID cardId) {
        super(ErrorCode.CARD_NOT_FOUND, "Card not found: " + cardId);
    }
}
