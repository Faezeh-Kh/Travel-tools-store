package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.admin.dto.ChangePasswordRequest;

// The hash upgrade and the session version check, against the real database. No test transaction: like real
// requests, each call commits on its own, so the upgrade's conditional UPDATE sees what the password change
// committed. Each test creates its own admins with unique usernames.
@SpringBootTest
class AdminUserDetailsServiceTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-admin-password";
    private static final String NEW_PASSWORD = "a-brand-new-password";

    @Autowired
    private AdminUserDetailsService adminUserDetailsService;

    @Autowired
    private AdminUserService adminUserService;

    @Autowired
    private AdminUserRepository adminUserRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    // {noop} is an outdated algorithm for the delegating encoder, so a login with it triggers an upgrade.
    private AdminUser createAdminWithOutdatedHash() {
        String username = "admin-" + UUID.randomUUID().toString().substring(0, 8);
        return adminUserRepository.save(new AdminUser(username, "{noop}" + PASSWORD));
    }

    private AdminUser reload(AdminUser admin) {
        return adminUserRepository.findByUsername(admin.getUsername()).orElseThrow();
    }

    @Test
    void hashUpgrade_storesTheNewHash_andKeepsTheCredentialsVersion() {
        AdminUser admin = createAdminWithOutdatedHash();
        UserDetails checkedByLogin = adminUserDetailsService.loadUserByUsername(admin.getUsername());
        String upgradedHash = passwordEncoder.encode(PASSWORD);

        UserDetails result = adminUserDetailsService.updatePassword(checkedByLogin, upgradedHash);

        AdminUser stored = reload(admin);
        assertThat(stored.getPasswordHash()).isEqualTo(upgradedHash).startsWith("{bcrypt}");
        assertThat(stored.getCredentialsVersion()).isEqualTo(admin.getCredentialsVersion());
        assertThat(result.getPassword()).isEqualTo(upgradedHash);
        assertThat(((AdminPrincipal) result).getCredentialsVersion()).isEqualTo(admin.getCredentialsVersion());
    }

    // A login checks the old password, a password change commits, then the login's upgrade runs. Storing the
    // upgrade would bring the old password back. The login still completes, with the principal it checked: its
    // session gets the old credentials version and is rejected.
    @Test
    void hashUpgrade_afterAConcurrentPasswordChange_doesNotRestoreTheOldPassword() {
        AdminUser admin = createAdminWithOutdatedHash();
        UserDetails checkedByLogin = adminUserDetailsService.loadUserByUsername(admin.getUsername());
        adminUserService.changePassword(admin.getUsername(), new ChangePasswordRequest(PASSWORD, NEW_PASSWORD));

        UserDetails result = adminUserDetailsService.updatePassword(checkedByLogin, passwordEncoder.encode(PASSWORD));

        AdminUser stored = reload(admin);
        assertThat(passwordEncoder.matches(NEW_PASSWORD, stored.getPasswordHash())).isTrue();
        assertThat(passwordEncoder.matches(PASSWORD, stored.getPasswordHash())).isFalse();
        long sessionVersion = ((AdminPrincipal) result).getCredentialsVersion();
        assertThat(sessionVersion).isEqualTo(admin.getCredentialsVersion());
        assertThat(adminUserDetailsService.isCurrent(admin.getUsername(), sessionVersion)).isFalse();
    }

    // The login's principal carries the version read with the hash; that is what the session will hold.
    @Test
    void loadUserByUsername_carriesTheCredentialsVersion() {
        AdminUser admin = createAdminWithOutdatedHash();
        adminUserService.changePassword(admin.getUsername(), new ChangePasswordRequest(PASSWORD, NEW_PASSWORD));

        AdminPrincipal principal = (AdminPrincipal) adminUserDetailsService.loadUserByUsername(admin.getUsername());

        assertThat(principal.getCredentialsVersion()).isEqualTo(reload(admin).getCredentialsVersion());
    }

    @Test
    void isCurrent_onlyForAnEnabledAdminWithTheSameVersion() {
        AdminUser admin = createAdminWithOutdatedHash();
        long loginVersion = admin.getCredentialsVersion();

        assertThat(adminUserDetailsService.isCurrent(admin.getUsername(), loginVersion)).isTrue();
        assertThat(adminUserDetailsService.isCurrent("no-such-admin", loginVersion)).isFalse();

        long newVersion = adminUserService.changePassword(admin.getUsername(),
                new ChangePasswordRequest(PASSWORD, NEW_PASSWORD));
        assertThat(adminUserDetailsService.isCurrent(admin.getUsername(), loginVersion)).isFalse();
        assertThat(adminUserDetailsService.isCurrent(admin.getUsername(), newVersion)).isTrue();

        AdminUser stored = reload(admin);
        stored.setEnabled(false);
        adminUserRepository.save(stored);
        assertThat(adminUserDetailsService.isCurrent(admin.getUsername(), stored.getCredentialsVersion())).isFalse();
    }
}
