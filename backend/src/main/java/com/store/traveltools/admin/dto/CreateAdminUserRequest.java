package com.store.traveltools.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import com.store.traveltools.admin.AdminCredentials;

// The new admin's username and initial password, plus the calling admin's own current password as confirmation.
// New admins always start enabled, and nothing else about an admin can be set through the API.
public record CreateAdminUserRequest(
        @NotBlank @Pattern(regexp = AdminCredentials.USERNAME_PATTERN,
                message = "Username must be 3-50 characters: letters, digits, '.', '_' or '-'.") String username,
        @NotNull @AdminPassword String password,
        @NotNull String currentPassword) {

    // Normalized before validation (Jackson builds the record first), so "Admin" and "admin" are the same name.
    public CreateAdminUserRequest {
        username = AdminCredentials.normalizeUsername(username);
    }

    // Keeps the passwords out of logs and error output if the request object is ever printed.
    @Override
    public String toString() {
        return "CreateAdminUserRequest[username=%s, password=***, currentPassword=***]".formatted(username);
    }
}
