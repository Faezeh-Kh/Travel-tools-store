package com.store.traveltools.category.dto;

import jakarta.validation.constraints.NotNull;

public record UpdateCategoryStatusRequest(@NotNull Boolean active) {
}
