package com.store.traveltools.admin;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.io.Serial;
import java.util.List;

// The logged-in admin as Spring Security sees it, plus the credentials version read in the same query as the
// password hash the login checks. The login hands that version to the session (SecurityJsonResponses). Reading it
// separately after the login could pick up a newer version - from a password change that committed meanwhile -
// and so accept a session that logged in with the old password.
public final class AdminPrincipal extends User {

    @Serial
    private static final long serialVersionUID = 1L;

    private final long credentialsVersion;

    // ROLE_ADMIN is what SecurityConfig's hasRole("ADMIN") checks.
    AdminPrincipal(String username, String passwordHash, boolean enabled, long credentialsVersion) {
        super(username, passwordHash, enabled, true, true, true, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        this.credentialsVersion = credentialsVersion;
    }

    public long getCredentialsVersion() {
        return credentialsVersion;
    }
}
