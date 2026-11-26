package com.store.traveltools.admin.dto;

import java.time.Instant;

// Deliberately has no password or hash field.
public record AdminUserResponse(Long id, String username, boolean enabled, Instant createdAt) {
}
