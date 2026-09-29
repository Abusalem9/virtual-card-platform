package com.nium.virtualcard.card.domain;

public enum CardStatus {
    ACTIVE,
    BLOCKED,
    CLOSED;

    /** CLOSED is terminal; ACTIVE and BLOCKED can move between each other or be closed. */
    public boolean canTransitionTo(CardStatus target) {
        return this != CLOSED && this != target;
    }
}
