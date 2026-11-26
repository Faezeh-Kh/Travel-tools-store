package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.HeldTransaction;
import com.store.traveltools.admin.dto.ChangePasswordRequest;
import com.store.traveltools.admin.dto.CreateAdminUserRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;

// Two admins' requests racing each other. No test transaction: each request runs in its own, independently
// committing transaction. Each test forces the interleaving it is about: the first request's transaction is held
// open (HeldTransaction) until the database reports the second one waiting for it, and only then commits.
@SpringBootTest
class AdminUserConcurrencyTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-admin-password";

    @Autowired
    private AdminUserService adminUserService;

    @Autowired
    private AdminUserRepository adminUserRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static String uniqueUsername() {
        return "admin-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private AdminUser createAdmin() {
        return adminUserRepository.save(new AdminUser(uniqueUsername(), passwordEncoder.encode(PASSWORD)));
    }

    private <T> HeldTransaction<T> holdOpen(Supplier<T> firstRequest) throws InterruptedException {
        return HeldTransaction.start(transactionManager, jdbcTemplate, firstRequest);
    }

    private static Throwable failureOf(Future<?> request) throws InterruptedException, TimeoutException {
        try {
            request.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return e.getCause();
        }
        throw new AssertionError("Expected the request to fail, but it succeeded.");
    }

    // Two sessions of the same admin change the password, both with the correct current password. The first has
    // locked the row but not committed; the second must wait for it, then find its "current password" outdated.
    // Without the row lock, the second would check against the old hash and overwrite the first's change.
    @Test
    void twoConcurrentPasswordChanges_onlyOneSucceeds() throws Exception {
        AdminUser admin = createAdmin();
        long versionBefore = admin.getCredentialsVersion();

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<Long> first = holdOpen(() -> adminUserService.changePassword(admin.getUsername(),
                        new ChangePasswordRequest(PASSWORD, "first-new-password")))) {
            Future<Long> second = executor.submit(() -> adminUserService.changePassword(admin.getUsername(),
                    new ChangePasswordRequest(PASSWORD, "second-new-password")));
            first.awaitAnotherTransactionBlocked();

            assertThat(first.commit()).isEqualTo(versionBefore + 1);
            assertThat(failureOf(second)).isInstanceOf(FieldValidationException.class);
        }

        AdminUser stored = adminUserRepository.findByUsername(admin.getUsername()).orElseThrow();
        assertThat(passwordEncoder.matches("first-new-password", stored.getPasswordHash())).isTrue();
        assertThat(stored.getCredentialsVersion()).isEqualTo(versionBefore + 1);
    }

    // Two admins each disable the other. Each request on its own is allowed (the other admin isn't the last
    // enabled one), but both together would leave no enabled admin. The second waits for the first's locks on all
    // enabled admins, then sees only one enabled admin left and is rejected.
    //
    // "The last enabled admin" counts every admin in the database, so the other enabled admins (created by other
    // tests) are disabled for the duration of this test and re-enabled afterwards.
    @Test
    void twoAdminsDisablingEachOther_leaveExactlyOneEnabled() throws Exception {
        List<Long> otherEnabledAdmins = jdbcTemplate.queryForList(
                "SELECT id FROM admin_users WHERE enabled", Long.class);
        jdbcTemplate.update("UPDATE admin_users SET enabled = FALSE WHERE enabled");
        try {
            AdminUser first = createAdmin();
            AdminUser second = createAdmin();

            try (ExecutorService executor = Executors.newSingleThreadExecutor();
                    HeldTransaction<?> firstDisablesSecond = holdOpen(
                            () -> adminUserService.setEnabled(second.getId(), false, first.getUsername()))) {
                Future<?> secondDisablesFirst = executor.submit(
                        () -> adminUserService.setEnabled(first.getId(), false, second.getUsername()));
                firstDisablesSecond.awaitAnotherTransactionBlocked();

                firstDisablesSecond.commit();
                assertThat(failureOf(secondDisablesFirst)).isInstanceOf(ConflictException.class)
                        .hasMessageContaining("last enabled admin");
            }

            assertThat(adminUserRepository.findById(first.getId()).orElseThrow().isEnabled()).isTrue();
            assertThat(adminUserRepository.findById(second.getId()).orElseThrow().isEnabled()).isFalse();
        } finally {
            jdbcTemplate.batchUpdate("UPDATE admin_users SET enabled = TRUE WHERE id = ?",
                    otherEnabledAdmins.stream().map(id -> new Object[] {id}).toList());
        }
    }

    // Two admins create the same username. Both pass the "already exists?" check, because neither sees the other's
    // uncommitted row; the second's insert then waits on the unique constraint and fails once the first commits.
    // That failure is a DataIntegrityViolationException, which the API answers with 409 (AdminUserControllerTest).
    @Test
    void twoConcurrentCreationsOfTheSameUsername_createOneAdmin() throws Exception {
        AdminUser caller = createAdmin();
        String username = uniqueUsername();
        CreateAdminUserRequest request = new CreateAdminUserRequest(username, "the-new-admins-password", PASSWORD);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> first = holdOpen(() -> adminUserService.createAdmin(request, caller.getUsername()))) {
            Future<?> second = executor.submit(() -> adminUserService.createAdmin(request, caller.getUsername()));
            first.awaitAnotherTransactionBlocked();

            first.commit();
            assertThat(failureOf(second)).isInstanceOf(DataIntegrityViolationException.class);
        }

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM admin_users WHERE username = ?",
                Integer.class, username)).isEqualTo(1);
    }
}
