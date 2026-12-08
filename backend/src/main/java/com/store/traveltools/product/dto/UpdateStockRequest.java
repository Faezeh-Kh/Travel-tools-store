package com.store.traveltools.product.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

// The counted stock (stockQuantity), and the stock the admin saw when counting (expectedStockQuantity). The update
// only applies if the stored stock still equals expectedStockQuantity: a sale or another admin's change in the
// meantime makes the count outdated, so it is a 409 instead of silently replacing the newer value.
public record UpdateStockRequest(
        @NotNull @PositiveOrZero Integer expectedStockQuantity,
        @NotNull @PositiveOrZero Integer stockQuantity) {
}
