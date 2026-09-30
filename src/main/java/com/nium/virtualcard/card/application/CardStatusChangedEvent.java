package com.nium.virtualcard.card.application;

import com.nium.virtualcard.card.domain.CardStatus;

import java.time.Instant;

public record CardStatusChangedEvent(Long cardId, CardStatus from, CardStatus to, Instant occurredAt) {
}
