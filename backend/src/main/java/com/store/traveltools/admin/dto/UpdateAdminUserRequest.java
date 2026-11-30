package com.store.traveltools.admin.dto;

import jakarta.validation.constraints.NotNull;

public record UpdateAdminUserRequest(@NotNull Boolean enabled) {
}
