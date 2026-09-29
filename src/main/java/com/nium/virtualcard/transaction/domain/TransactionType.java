package com.nium.virtualcard.transaction.domain;

public enum TransactionType {
    /** Funding credited when a card is issued with a non-zero initial balance. */
    ISSUANCE,
    TOP_UP,
    SPEND
}
