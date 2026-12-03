package com.store.traveltools.product.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

// Query parameters of the admin product list. Without categoryId or active, every product matches.
public record AdminProductSearchRequest(
        Long categoryId,
        Boolean active,
        @Min(0) Integer page,
        @Min(1) @Max(100) Integer size) {

    // Boxed types so an absent parameter binds to null (see ProductSearchRequest).
    public AdminProductSearchRequest {
        if (page == null) {
            page = 0;
        }
        if (size == null) {
            size = 20;
        }
    }
}
