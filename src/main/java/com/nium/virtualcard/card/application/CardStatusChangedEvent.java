package com.nium.virtualcard.card.application;

import com.nium.virtualcard.card.domain.CardStatus;

import java.time.Instant;
import java.util.UUID;

public record CardStatusChangedEvent(UUID cardId, CardStatus from, CardStatus to, Instant occurredAt) {
}
