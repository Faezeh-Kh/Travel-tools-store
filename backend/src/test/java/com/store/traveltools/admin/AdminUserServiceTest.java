package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.admin.dto.AdminUserResponse;
import com.store.traveltools.admin.dto.ChangePasswordRequest;
import com.store.traveltools.admin.dto.CreateAdminUserRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;

// Runs against the real database and password encoder: the rules depend on the locking queries and on real
// hashes. Each test's transaction is rolled back; stored() writes pending changes and reads the row back from the
// database, so assertions check what was persisted rather than Hibernate's in-memory object. Ending sessions is observed through the credentials version;
// that the version check really rejects such sessions is AdminAuthenticationIntegrationTest's subject.
@SpringBootTest
@Transactional
class AdminUserServiceTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-admin-password";

    @Autowired
    private AdminUserService adminUserService;

    @Autowired
    private AdminUserRepository adminUserRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private EntityManager entityManager;

    private static String uniqueUsername() {
        return "admin-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private AdminUser createAdmin(String username) {
        return adminUserRepository.save(new AdminUser(username, passwordEncoder.encode(PASSWORD)));
    }

    private AdminUser stored(Long id) {
        entityManager.flush();
        entityManager.clear();
        return adminUserRepository.findById(id).orElseThrow();
    }

    @Test
    void createAdmin_storesAnEncodedPasswordAndStartsEnabled() {
        AdminUser caller = createAdmin(uniqueUsername());
        String username = uniqueUsername();

        AdminUserResponse created = adminUserService.createAdmin(
                new CreateAdminUserRequest(username, "the-new-admins-password", PASSWORD), caller.getUsername());

        assertThat(created.enabled()).isTrue();
        assertThat(created.createdAt()).isNotNull();
        AdminUser stored = stored(created.id());
        assertThat(stored.getPasswordHash()).startsWith("{bcrypt}");
        assertThat(passwordEncoder.matches("the-new-admins-password", stored.getPasswordHash())).isTrue();
    }

    @Test
    void createAdmin_rejectsATakenUsername() {
        AdminUser caller = createAdmin(uniqueUsername());
        String username = uniqueUsername();
        createAdmin(username);

        assertThatThrownBy(() -> adminUserService.createAdmin(
                new CreateAdminUserRequest(username, PASSWORD, PASSWORD), caller.getUsername()))
                .isInstanceOf(ConflictException.class);
    }

    // Checked before anything else, so a wrong password reveals nothing, not even whether the username is taken.
    @Test
    void createAdmin_requiresTheCallersOwnCurrentPassword() {
        AdminUser caller = createAdmin(uniqueUsername());
        String takenUsername = createAdmin(uniqueUsername()).getUsername();
        String freeUsername = uniqueUsername();

        for (String username : List.of(freeUsername, takenUsername)) {
            assertThatThrownBy(() -> adminUserService.createAdmin(
                    new CreateAdminUserRequest(username, PASSWORD, "not-my-password"), caller.getUsername()))
                    .isInstanceOf(FieldValidationException.class)
                    .extracting(ex -> ((FieldValidationException) ex).getField()).isEqualTo("currentPassword");
        }
        assertThat(adminUserRepository.existsByUsername(freeUsername)).isFalse();
    }

    @Test
    void listAdmins_includesDisabledAdmins() {
        AdminUser disabled = createAdmin(uniqueUsername());
        disabled.setEnabled(false);

        List<AdminUserResponse> admins = adminUserService.listAdmins();

        assertThat(admins).extracting(AdminUserResponse::username).contains(disabled.getUsername());
    }

    @Test
    void disable_disablesAnotherAdmin_andEndsOnlyTheirSessions() {
        AdminUser current = createAdmin(uniqueUsername());
        AdminUser other = createAdmin(uniqueUsername());
        long otherVersionBefore = other.getCredentialsVersion();
        long currentVersionBefore = current.getCredentialsVersion();

        AdminUserResponse response = adminUserService.setEnabled(other.getId(), false, current.getUsername());

        assertThat(response.enabled()).isFalse();
        AdminUser stored = stored(other.getId());
        assertThat(stored.isEnabled()).isFalse();
        assertThat(stored.getCredentialsVersion()).isEqualTo(otherVersionBefore + 1);
        assertThat(stored(current.getId()).getCredentialsVersion()).isEqualTo(currentVersionBefore);
    }

    @Test
    void disable_ownAccountIsRejected() {
        AdminUser current = createAdmin(uniqueUsername());
        createAdmin(uniqueUsername());

        assertThatThrownBy(() -> adminUserService.setEnabled(current.getId(), false, current.getUsername()))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("your own account");
        assertThat(stored(current.getId()).isEnabled()).isTrue();
    }

    // Reached when the caller is not itself an enabled admin in the database (in practice its session would
    // already have ended); the rule itself must hold regardless of who calls.
    @Test
    void disable_theLastEnabledAdminIsRejected() {
        AdminUser last = createAdmin(uniqueUsername());
        adminUserRepository.findAllByOrderByUsernameAsc().stream()
                .filter(admin -> !admin.getId().equals(last.getId()))
                .forEach(admin -> admin.setEnabled(false));

        assertThatThrownBy(() -> adminUserService.setEnabled(last.getId(), false, "someone-else"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("last enabled admin");
    }

    @Test
    void disable_anAlreadyDisabledAdminChangesNothing() {
        AdminUser current = createAdmin(uniqueUsername());
        AdminUser other = createAdmin(uniqueUsername());
        other.setEnabled(false);
        long versionBefore = other.getCredentialsVersion();

        assertThat(adminUserService.setEnabled(other.getId(), false, current.getUsername()).enabled()).isFalse();
        assertThat(stored(other.getId()).getCredentialsVersion()).isEqualTo(versionBefore);
    }

    // Re-enabling keeps the version the disable set, so sessions from before the disable stay rejected.
    @Test
    void enable_reEnablesADisabledAdmin_withoutRevivingOldSessions() {
        AdminUser current = createAdmin(uniqueUsername());
        AdminUser other = createAdmin(uniqueUsername());
        long versionWhileEnabled = other.getCredentialsVersion();
        other.setEnabled(false);

        assertThat(adminUserService.setEnabled(other.getId(), true, current.getUsername()).enabled()).isTrue();
        AdminUser stored = stored(other.getId());
        assertThat(stored.isEnabled()).isTrue();
        assertThat(stored.getCredentialsVersion()).isEqualTo(versionWhileEnabled + 1);
    }

    @Test
    void setEnabled_unknownAdminIsNotFound() {
        assertThatThrownBy(() -> adminUserService.setEnabled(Long.MAX_VALUE, true, "anyone"))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminUserService.getAdmin(Long.MAX_VALUE)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void changePassword_replacesTheHash_andReturnsANewCredentialsVersion() {
        AdminUser admin = createAdmin(uniqueUsername());
        long versionBefore = admin.getCredentialsVersion();

        long newVersion = adminUserService.changePassword(admin.getUsername(),
                new ChangePasswordRequest(PASSWORD, "a-brand-new-password"));

        AdminUser stored = stored(admin.getId());
        assertThat(passwordEncoder.matches("a-brand-new-password", stored.getPasswordHash())).isTrue();
        assertThat(passwordEncoder.matches(PASSWORD, stored.getPasswordHash())).isFalse();
        assertThat(newVersion).isEqualTo(versionBefore + 1).isEqualTo(stored.getCredentialsVersion());
    }

    @Test
    void changePassword_rejectsAWrongCurrentPassword_andKeepsTheVersion() {
        AdminUser admin = createAdmin(uniqueUsername());
        String hashBefore = admin.getPasswordHash();
        long versionBefore = admin.getCredentialsVersion();

        assertThatThrownBy(() -> adminUserService.changePassword(admin.getUsername(),
                new ChangePasswordRequest("not-the-password", "a-brand-new-password")))
                .isInstanceOf(FieldValidationException.class)
                .extracting(ex -> ((FieldValidationException) ex).getField()).isEqualTo("currentPassword");
        AdminUser stored = stored(admin.getId());
        assertThat(stored.getPasswordHash()).isEqualTo(hashBefore);
        assertThat(stored.getCredentialsVersion()).isEqualTo(versionBefore);
    }

    // BCrypt can't process more than 72 bytes; an over-long guess must be an ordinary "incorrect", not a 500.
    @Test
    void changePassword_treatsAnOverlongCurrentPasswordAsIncorrect() {
        AdminUser admin = createAdmin(uniqueUsername());

        assertThatThrownBy(() -> adminUserService.changePassword(admin.getUsername(),
                new ChangePasswordRequest("x".repeat(100), "a-brand-new-password")))
                .isInstanceOf(FieldValidationException.class);
    }

    @Test
    void changePassword_rejectsReusingTheCurrentPassword() {
        AdminUser admin = createAdmin(uniqueUsername());

        assertThatThrownBy(() -> adminUserService.changePassword(admin.getUsername(),
                new ChangePasswordRequest(PASSWORD, PASSWORD)))
                .isInstanceOf(FieldValidationException.class)
                .extracting(ex -> ((FieldValidationException) ex).getField()).isEqualTo("newPassword");
    }
}
