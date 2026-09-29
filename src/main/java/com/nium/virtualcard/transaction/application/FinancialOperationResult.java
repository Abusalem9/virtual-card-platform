package com.nium.virtualcard.transaction.application;

import com.nium.virtualcard.card.domain.DeclineReason;
import com.nium.virtualcard.transaction.domain.CardTransaction;
import com.nium.virtualcard.transaction.domain.TransactionStatus;

/** Outcome of a spend/top-up: the recorded transaction plus whether it was replayed from an earlier request. */
public record FinancialOperationResult(CardTransaction transaction, boolean replayed) {

    public boolean successful() {
        return transaction.getStatus() != TransactionStatus.DECLINED;
    }

    /** Null when the operation succeeded. */
    public DeclineReason declineReason() {
        return successful() ? null : DeclineReason.valueOf(transaction.getFailureCode());
    }

    public String failureCode() {
        DeclineReason reason = declineReason();
        return reason == null ? null : reason.name();
    }

    public String failureMessage() {
        DeclineReason reason = declineReason();
        return reason == null ? null : reason.message();
    }
}
