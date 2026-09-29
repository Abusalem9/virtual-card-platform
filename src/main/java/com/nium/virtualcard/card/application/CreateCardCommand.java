package com.nium.virtualcard.card.application;

import java.math.BigDecimal;
import java.time.Instant;

/** Input of the issuance use case, independent of the HTTP request shape. */
public record CreateCardCommand(String cardholderName, BigDecimal initialBalance, Instant expiresAt) {
}
