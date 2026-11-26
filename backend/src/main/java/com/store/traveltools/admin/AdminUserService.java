package com.store.traveltools.admin;

import java.util.List;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.store.traveltools.admin.dto.AdminUserResponse;
import com.store.traveltools.admin.dto.ChangePasswordRequest;
import com.store.traveltools.admin.dto.CreateAdminUserRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;

// Ending sessions: a password change and disabling an admin increase the admin's credentials version (see
// AdminUser), and AdminSessionVersionFilter rejects every session that logged in with an older one. Because the
// check reads the committed database row, it only takes effect once these transactions commit.
@Service
@Transactional(readOnly = true)
public class AdminUserService {

    private final AdminUserRepository adminUserRepository;
    private final PasswordEncoder passwordEncoder;

    public AdminUserService(AdminUserRepository adminUserRepository, PasswordEncoder passwordEncoder) {
        this.adminUserRepository = adminUserRepository;
        this.passwordEncoder = passwordEncoder;
    }

    // Not paginated: a store has a handful of admins.
    public List<AdminUserResponse> listAdmins() {
        return adminUserRepository.findAllByOrderByUsernameAsc().stream()
                .map(AdminUserService::toResponse)
                .toList();
    }

    public AdminUserResponse getAdmin(Long id) {
        return adminUserRepository.findById(id).map(AdminUserService::toResponse).orElseThrow(() -> notFound(id));
    }

    // Requires the calling admin's own password: someone at an unlocked, logged-in browser would otherwise be able
    // to create an account of their own, which keeps working after the borrowed session ends.
    //
    // The existence check gives a clear 409 in the normal case; the unique constraint still decides if two
    // requests create the same username at the same moment (GlobalExceptionHandler maps that to 409 too).
    @Transactional
    public AdminUserResponse createAdmin(CreateAdminUserRequest request, String currentUsername) {
        AdminUser currentAdmin = adminUserRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new NotFoundException("Admin not found."));
        verifyCurrentPassword(currentAdmin, request.currentPassword());
        if (adminUserRepository.existsByUsername(request.username())) {
            throw new ConflictException("An admin named %s already exists.".formatted(request.username()));
        }
        AdminUser adminUser = new AdminUser(request.username(), passwordEncoder.encode(request.password()));
        return toResponse(adminUserRepository.save(adminUser));
    }

    // Two rules protect against locking everyone out: an admin can't disable themselves, and the last
    // enabled admin can't be disabled. The second is checked under locks on all enabled admins (see
    // AdminUserRepository.lockAllEnabled), so two admins disabling each other at once can't both succeed.
    @Transactional
    public AdminUserResponse setEnabled(Long id, boolean enabled, String currentUsername) {
        if (!enabled) {
            return disable(id, currentUsername);
        }
        AdminUser adminUser = adminUserRepository.lockById(id).orElseThrow(() -> notFound(id));
        adminUser.setEnabled(true);
        return toResponse(adminUser);
    }

    private AdminUserResponse disable(Long id, String currentUsername) {
        List<AdminUser> enabledAdmins = adminUserRepository.lockAllEnabled();
        AdminUser adminUser = adminUserRepository.lockById(id).orElseThrow(() -> notFound(id));
        if (!adminUser.isEnabled()) {
            return toResponse(adminUser);
        }
        if (adminUser.getUsername().equals(currentUsername)) {
            throw new ConflictException("You cannot disable your own account.");
        }
        if (enabledAdmins.size() <= 1) {
            throw new ConflictException("The last enabled admin cannot be disabled.");
        }
        // Also ends the disabled admin's sessions (a new credentials version).
        adminUser.setEnabled(false);
        return toResponse(adminUser);
    }

    // Requires the current password even though the admin is logged in, so someone who finds an unlocked,
    // logged-in browser can't take over the account by changing its password.
    //
    // The row lock serializes two changes of the same admin: the second waits, then finds that the "current
    // password" it was given no longer matches. Returns the new credentials version: every session that logged in
    // before is rejected from now on, so the caller hands this version to the session making the request to keep
    // it logged in.
    @Transactional
    public long changePassword(String username, ChangePasswordRequest request) {
        AdminUser adminUser = adminUserRepository.lockByUsername(username)
                .orElseThrow(() -> new NotFoundException("Admin not found."));
        verifyCurrentPassword(adminUser, request.currentPassword());
        if (request.newPassword().equals(request.currentPassword())) {
            throw new FieldValidationException("newPassword", "New password must differ from the current one.");
        }
        adminUser.changePassword(passwordEncoder.encode(request.newPassword()));
        return adminUser.getCredentialsVersion();
    }

    private void verifyCurrentPassword(AdminUser adminUser, String currentPassword) {
        if (!passwordEncoder.matches(currentPassword, adminUser.getPasswordHash())) {
            throw new FieldValidationException("currentPassword", "Current password is incorrect.");
        }
    }

    private static NotFoundException notFound(Long id) {
        return new NotFoundException("Admin not found: " + id);
    }

    private static AdminUserResponse toResponse(AdminUser adminUser) {
        return new AdminUserResponse(adminUser.getId(), adminUser.getUsername(), adminUser.isEnabled(),
                adminUser.getCreatedAt());
    }
}
