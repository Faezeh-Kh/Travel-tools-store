package com.store.traveltools.admin.dto;

import jakarta.validation.constraints.NotNull;

public record ChangePasswordRequest(
        @NotNull String currentPassword,
        @NotNull @AdminPassword String newPassword) {

    @Override
    public String toString() {
        return "ChangePasswordRequest[currentPassword=***, newPassword=***]";
    }
}
