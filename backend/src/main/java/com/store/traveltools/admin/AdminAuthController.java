package com.store.traveltools.admin;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.store.traveltools.admin.dto.ChangePasswordRequest;
import com.store.traveltools.admin.dto.CurrentAdminResponse;
import com.store.traveltools.common.OpenApiConfig;
import com.store.traveltools.security.AdminSessionVersionFilter;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

// Login and logout themselves are not here: Spring Security's filters handle POST /api/admin/auth/login and
// POST /api/admin/auth/logout before any controller runs (see SecurityConfig).
@RestController
@RequestMapping("/api/admin/auth")
public class AdminAuthController {

    private final AdminUserService adminUserService;

    public AdminAuthController(AdminUserService adminUserService) {
        this.adminUserService = adminUserService;
    }

    // Asking Spring for the CsrfToken makes it generate one and send it as the XSRF-TOKEN cookie. A client
    // calls this whenever it has no such cookie: before its first login and after logging out. A successful
    // login replaces the token and its response already sets the new cookie, so no call is needed after login.
    @Operation(summary = "Issue a CSRF token",
            description = "Sets the XSRF-TOKEN cookie. Send its value in the X-XSRF-TOKEN header on every "
                    + "state-changing /api/admin request, including login and logout.")
    @GetMapping("/csrf")
    public ResponseEntity<Void> csrf(CsrfToken csrfToken) {
        csrfToken.getToken();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @Operation(summary = "The logged-in admin")
    @SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
    @GetMapping("/me")
    public CurrentAdminResponse me(Authentication authentication) {
        return new CurrentAdminResponse(authentication.getName());
    }

    // The service has committed when it returns; only then does this session take the new credentials version.
    // Every other session of this admin still holds the old one and is rejected from now on.
    @Operation(summary = "Change the logged-in admin's password",
            description = "Requires the current password. Logs out the admin's other sessions; this one stays "
                    + "logged in.")
    @SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
    @PutMapping("/password")
    public ResponseEntity<Void> changePassword(Authentication authentication,
            @Valid @RequestBody ChangePasswordRequest request, HttpSession session) {
        long newCredentialsVersion = adminUserService.changePassword(authentication.getName(), request);
        AdminSessionVersionFilter.rememberCredentialsVersion(session, newCredentialsVersion);
        return ResponseEntity.noContent().build();
    }
}
