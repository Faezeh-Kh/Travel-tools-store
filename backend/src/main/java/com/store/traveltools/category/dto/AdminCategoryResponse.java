package com.store.traveltools.category.dto;

// A category as admins see it: unlike CategoryResponse (the storefront's), it includes inactive ones and says so.
public record AdminCategoryResponse(Long id, String name, String slug, String description, String imageUrl,
        boolean active) {
}
