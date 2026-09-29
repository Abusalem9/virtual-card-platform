package com.nium.virtualcard.common.exception;

import com.nium.virtualcard.card.domain.CardStatus;

public class InvalidStatusTransitionException extends ApiException {
    public InvalidStatusTransitionException(CardStatus from, CardStatus to) {
        super(ErrorCode.INVALID_STATUS_TRANSITION, "Card cannot move from " + from + " to " + to);
    }
}
