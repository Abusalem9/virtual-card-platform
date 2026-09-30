package com.nium.virtualcard.card.application;

import java.math.BigDecimal;
import java.time.Instant;

/** Published inside the issuing transaction; other modules react without the card module knowing them. */
public record CardIssuedEvent(Long cardId, BigDecimal initialBalance, Instant expiresAt, Instant occurredAt) {
}
