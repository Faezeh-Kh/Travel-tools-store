package com.store.traveltools.admin;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import jakarta.persistence.LockModeType;

// Extends the bare Repository marker, like OrderRepository: only the operations declared here exist, and
// in particular there is no delete. Admins are disabled, never deleted.
public interface AdminUserRepository extends Repository<AdminUser, Long> {

    AdminUser save(AdminUser adminUser);

    Optional<AdminUser> findById(Long id);

    Optional<AdminUser> findByUsername(String username);

    boolean existsByUsername(String username);

    List<AdminUser> findAllByOrderByUsernameAsc();

    // SELECT ... FOR UPDATE on every enabled admin, sorted by id. Disabling an admin takes these locks
    // before counting, so two admins disabling each other at the same time are serialized: the second
    // one waits, then sees the first one's change and finds only one enabled admin left.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AdminUser a where a.enabled = true order by a.id")
    List<AdminUser> lockAllEnabled();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AdminUser a where a.id = :id")
    Optional<AdminUser> lockById(Long id);

    // Used by a password change: a second change of the same admin waits here, then checks its "current password"
    // against the hash the first one stored.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AdminUser a where a.username = :username")
    Optional<AdminUser> lockByUsername(String username);

    // Empty for an unknown or disabled admin. Read on every admin request (AdminSessionVersionFilter).
    @Query("select a.credentialsVersion from AdminUser a where a.username = :username and a.enabled = true")
    Optional<Long> findEnabledCredentialsVersion(String username);

    // Replaces the hash only if it is still the one the login checked. If the password was changed in between, it
    // matches no row, so an upgrade can never bring back the old password. Same password, so the credentials version
    // stays. Returns the number of updated rows (0 or 1).
    @Modifying
    @Query(value = """
            UPDATE admin_users SET password_hash = :newHash, updated_at = now()
            WHERE username = :username AND password_hash = :expectedHash
            """, nativeQuery = true)
    int upgradePasswordHash(String username, String expectedHash, String newHash);
}
