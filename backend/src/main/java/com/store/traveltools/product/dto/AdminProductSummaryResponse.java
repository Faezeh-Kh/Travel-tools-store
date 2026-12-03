package com.store.traveltools.product.dto;

import java.time.Instant;

// One row of the admin product list.
public record AdminProductSummaryResponse(Long id, String name, String slug, Long categoryId, String categoryName,
        boolean active, Instant updatedAt) {
}
