package com.nium.virtualcard.card.api;

import com.nium.virtualcard.card.domain.Card;
import com.nium.virtualcard.card.domain.CardStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record CardResponse(
        UUID id,
        String cardholderName,
        BigDecimal balance,
        CardStatus status,
        Instant createdAt,
        Instant expiresAt
) {
    public static CardResponse from(Card card) {
        return new CardResponse(
                card.getId(),
                card.getCardholderName(),
                card.getBalance(),
                card.getStatus(),
                card.getCreatedAt(),
                card.getExpiresAt()
        );
    }
}
