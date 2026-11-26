package com.store.traveltools.admin;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsPasswordService;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// How Spring Security finds admins. Spring Boot wires this single UserDetailsService, together with the
// PasswordEncoder bean, into the authentication provider that the login endpoint uses; AdminSessionVersionFilter
// asks it on every admin request whether the session is still current.
//
// UserDetailsPasswordService is the "upgrade" hook: after a successful login, if the stored hash uses an
// outdated algorithm or strength (the PasswordEncoder decides), Spring re-encodes the password the user
// just typed and calls updatePassword to store the new hash.
@Service
@Transactional(readOnly = true)
public class AdminUserDetailsService implements UserDetailsService, UserDetailsPasswordService {

    private final AdminUserRepository adminUserRepository;

    public AdminUserDetailsService(AdminUserRepository adminUserRepository) {
        this.adminUserRepository = adminUserRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        return adminUserRepository.findByUsername(AdminCredentials.normalizeUsername(username))
                .map(AdminUserDetailsService::toPrincipal)
                // The message never reaches the client: every login failure gets the same response.
                .orElseThrow(() -> new UsernameNotFoundException("Unknown admin."));
    }

    // Stores the new hash only if the stored one is still the hash this login checked (user.getPassword()). If the
    // password was changed meanwhile, nothing is stored: the login has already succeeded with the old password, but
    // its session carries the old credentials version and is rejected on its first request.
    @Override
    @Transactional
    public UserDetails updatePassword(UserDetails user, String newPasswordHash) {
        AdminPrincipal principal = (AdminPrincipal) user;
        int updated = adminUserRepository.upgradePasswordHash(
                principal.getUsername(), principal.getPassword(), newPasswordHash);
        if (updated == 0) {
            return principal;
        }
        return new AdminPrincipal(principal.getUsername(), newPasswordHash, principal.isEnabled(),
                principal.getCredentialsVersion());
    }

    // Whether a session that logged in with this credentials version may still be used: the admin exists, is
    // enabled, and neither changed their password nor was disabled since.
    public boolean isCurrent(String username, long credentialsVersion) {
        return adminUserRepository.findEnabledCredentialsVersion(username)
                .map(current -> current == credentialsVersion)
                .orElse(false);
    }

    // A disabled admin is still found, but marked disabled, so Spring rejects the login. The client sees the
    // same failure as for a wrong password.
    private static AdminPrincipal toPrincipal(AdminUser adminUser) {
        return new AdminPrincipal(adminUser.getUsername(), adminUser.getPasswordHash(), adminUser.isEnabled(),
                adminUser.getCredentialsVersion());
    }
}
