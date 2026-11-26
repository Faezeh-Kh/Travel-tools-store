package com.store.traveltools.admin;

import java.time.Instant;
import java.util.Objects;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "admin_users")
public class AdminUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String username;

    // Never the plain password: always an encoded hash from the application's PasswordEncoder.
    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private boolean enabled;

    // Sessions logged in with an older version are rejected (see AdminSessionVersionFilter). Changed only through
    // changePassword and setEnabled, which callers run under a row lock (AdminUserRepository.lockBy...).
    @Column(name = "credentials_version", nullable = false)
    private long credentialsVersion;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AdminUser() {
    }

    // Package-private: admins are created only by this package (the bootstrap and AdminUserService).
    AdminUser(String username, String passwordHash) {
        this.username = Objects.requireNonNull(username, "username");
        this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
        this.enabled = true;
    }

    // A new password: every session logged in with the old one must end. (Re-hashing the same password with a newer
    // algorithm is a different operation that keeps the sessions; see AdminUserRepository.upgradePasswordHash.)
    void changePassword(String newPasswordHash) {
        this.passwordHash = Objects.requireNonNull(newPasswordHash, "newPasswordHash");
        credentialsVersion++;
    }

    // Disabling ends the admin's sessions. Re-enabling doesn't change the version, so a session from before the
    // disable stays rejected: the admin has to log in again.
    void setEnabled(boolean enabled) {
        if (this.enabled && !enabled) {
            credentialsVersion++;
        }
        this.enabled = enabled;
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public long getCredentialsVersion() {
        return credentialsVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
