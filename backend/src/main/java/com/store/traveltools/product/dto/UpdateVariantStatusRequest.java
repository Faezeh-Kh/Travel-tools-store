package com.store.traveltools.product.dto;

import jakarta.validation.constraints.NotNull;

public record UpdateVariantStatusRequest(@NotNull Boolean active) {
}
