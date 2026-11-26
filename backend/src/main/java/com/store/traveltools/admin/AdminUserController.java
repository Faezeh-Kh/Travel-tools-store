package com.store.traveltools.admin;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.store.traveltools.admin.dto.AdminUserResponse;
import com.store.traveltools.admin.dto.CreateAdminUserRequest;
import com.store.traveltools.admin.dto.UpdateAdminUserRequest;
import com.store.traveltools.common.OpenApiConfig;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@RestController
@RequestMapping("/api/admin/users")
@SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
public class AdminUserController {

    private final AdminUserService adminUserService;

    public AdminUserController(AdminUserService adminUserService) {
        this.adminUserService = adminUserService;
    }

    @GetMapping
    public List<AdminUserResponse> listAdmins() {
        return adminUserService.listAdmins();
    }

    @GetMapping("/{id}")
    public AdminUserResponse getAdmin(@PathVariable Long id) {
        return adminUserService.getAdmin(id);
    }

    // @ResponseStatus only documents the 201 for springdoc; the ResponseEntity sets it (as in OrderController).
    @Operation(summary = "Create an admin",
            description = "currentPassword is the calling admin's own password, as confirmation. A wrong one is a "
                    + "400 field error on currentPassword.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<AdminUserResponse> createAdmin(@Valid @RequestBody CreateAdminUserRequest request,
            Authentication authentication) {
        AdminUserResponse created = adminUserService.createAdmin(request, authentication.getName());
        return ResponseEntity.created(URI.create("/api/admin/users/" + created.id())).body(created);
    }

    @PatchMapping("/{id}")
    public AdminUserResponse updateAdmin(@PathVariable Long id, @Valid @RequestBody UpdateAdminUserRequest request,
            Authentication authentication) {
        return adminUserService.setEnabled(id, request.enabled(), authentication.getName());
    }
}
