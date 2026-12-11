package com.store.traveltools.product.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

// A product as admins see it: active or not, with all of its variants (active and inactive).
public record AdminProductResponse(
        Long id,
        String name,
        String slug,
        String shortDescription,
        String description,
        Long categoryId,
        String categoryName,
        boolean categoryActive,
        List<AdminProductImageResponse> images,
        Map<String, String> specifications,
        boolean active,
        Instant createdAt,
        Instant updatedAt,
        List<AdminProductVariantResponse> variants) {
}
