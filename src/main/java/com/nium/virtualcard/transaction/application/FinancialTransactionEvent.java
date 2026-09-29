package com.nium.virtualcard.transaction.application;

import com.nium.virtualcard.transaction.domain.TransactionStatus;
import com.nium.virtualcard.transaction.domain.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Published after every completed spend/top-up attempt (successful or declined). */
public record FinancialTransactionEvent(
        UUID cardId,
        UUID transactionId,
        TransactionType type,
        TransactionStatus status,
        BigDecimal amount,
        String failureCode,
        Instant occurredAt
) {
}
