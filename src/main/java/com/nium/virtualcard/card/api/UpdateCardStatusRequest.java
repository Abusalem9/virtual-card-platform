package com.nium.virtualcard.card.api;

import com.nium.virtualcard.card.domain.CardStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateCardStatusRequest(@NotNull CardStatus status) {
}
