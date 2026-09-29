package com.nium.virtualcard.card.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Published inside the issuing transaction; other modules react without the card module knowing them. */
public record CardIssuedEvent(UUID cardId, BigDecimal initialBalance, Instant expiresAt, Instant occurredAt) {
}
