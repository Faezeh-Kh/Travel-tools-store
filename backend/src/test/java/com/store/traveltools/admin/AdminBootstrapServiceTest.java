package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.admin.AdminBootstrapService.Outcome;

// Each test runs in a transaction that is rolled back afterwards, so the marker row each test deletes or
// creates never affects other tests.
@SpringBootTest
@Transactional
class AdminBootstrapServiceTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-bootstrap-password";

    @Autowired
    private AdminBootstrapService bootstrapService;

    @Autowired
    private AdminUserRepository adminUserRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    @BeforeEach
    void startFromAFreshDatabase() {
        jdbcTemplate.update("DELETE FROM admin_bootstrap");
    }

    private boolean markerExists() {
        return jdbcTemplate.queryForObject("SELECT EXISTS (SELECT 1 FROM admin_bootstrap)", Boolean.class);
    }

    @Test
    void createsTheFirstAdminOnce_withAnEncodedPasswordAndUsernameNormalized() {
        Outcome outcome = bootstrapService.bootstrap(" First.Admin ", PASSWORD);

        assertThat(outcome).isEqualTo(Outcome.CREATED);
        // Read back from the database, not Hibernate's in-memory object.
        entityManager.flush();
        entityManager.clear();
        AdminUser admin = adminUserRepository.findByUsername("first.admin").orElseThrow();
        assertThat(admin.isEnabled()).isTrue();
        assertThat(admin.getPasswordHash()).startsWith("{bcrypt}").doesNotContain(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, admin.getPasswordHash())).isTrue();
        assertThat(markerExists()).isTrue();
    }

    @Test
    void settingsLeftInPlace_areIgnoredAfterTheFirstRun() {
        bootstrapService.bootstrap("first-admin", PASSWORD);

        Outcome second = bootstrapService.bootstrap("second-admin", PASSWORD);

        assertThat(second).isEqualTo(Outcome.ALREADY_COMPLETED);
        assertThat(adminUserRepository.existsByUsername("second-admin")).isFalse();
    }

    // The marker, not the number of admins, decides: with every admin disabled, a restart with the settings
    // still present must not create a new admin.
    @Test
    void doesNotRecreateAnAdmin_whenEveryAdminWasDisabledAfterSetup() {
        bootstrapService.bootstrap("first-admin", PASSWORD);
        jdbcTemplate.update("UPDATE admin_users SET enabled = FALSE");

        Outcome outcome = bootstrapService.bootstrap("replacement-admin", PASSWORD);

        assertThat(outcome).isEqualTo(Outcome.ALREADY_COMPLETED);
        assertThat(adminUserRepository.existsByUsername("replacement-admin")).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM admin_users WHERE enabled", Integer.class))
                .isZero();
    }

    @Test
    void withoutSettings_reportsWhetherSetupIsStillPending() {
        assertThat(bootstrapService.bootstrap("", "")).isEqualTo(Outcome.NOT_CONFIGURED);
        assertThat(markerExists()).isFalse();

        jdbcTemplate.update("INSERT INTO admin_bootstrap (id) VALUES (1)");

        assertThat(bootstrapService.bootstrap(null, null)).isEqualTo(Outcome.NOTHING_TO_DO);
    }

    @Test
    void onlyOneSetting_stopsStartup() {
        assertThatThrownBy(() -> bootstrapService.bootstrap("first-admin", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("both");
        assertThatThrownBy(() -> bootstrapService.bootstrap(" ", PASSWORD))
                .isInstanceOf(IllegalStateException.class);
    }

    // After setup the settings are ignored whatever they contain, so removing them one at a time (or leaving an
    // invalid leftover) can't stop the application from starting.
    @Test
    void afterSetup_leftoverSettings_areIgnoredEvenWhenIncompleteOrInvalid() {
        bootstrapService.bootstrap("first-admin", PASSWORD);

        assertThat(bootstrapService.bootstrap("first-admin", "")).isEqualTo(Outcome.ALREADY_COMPLETED);
        assertThat(bootstrapService.bootstrap("", PASSWORD)).isEqualTo(Outcome.ALREADY_COMPLETED);
        assertThat(bootstrapService.bootstrap("no spaces allowed", "short")).isEqualTo(Outcome.ALREADY_COMPLETED);
    }

    @Test
    void anUnacceptablePassword_stopsStartupWithoutRevealingIt_andClaimsNothing() {
        String weakPassword = "too-short";

        assertThatThrownBy(() -> bootstrapService.bootstrap("first-admin", weakPassword))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_BOOTSTRAP_PASSWORD")
                .hasMessageNotContaining(weakPassword);
        assertThat(markerExists()).isFalse();
        assertThat(adminUserRepository.existsByUsername("first-admin")).isFalse();
    }

    @Test
    void anInvalidUsername_stopsStartup() {
        assertThatThrownBy(() -> bootstrapService.bootstrap("no spaces allowed", PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_BOOTSTRAP_USERNAME");
        assertThat(markerExists()).isFalse();
    }

    // After the documented recovery step (deleting the marker by hand), reusing an existing username fails
    // instead of overwriting that admin's password.
    @Test
    void anExistingUsername_isNotOverwritten() {
        adminUserRepository.save(new AdminUser("existing-admin", passwordEncoder.encode("the-original-password")));

        assertThatThrownBy(() -> bootstrapService.bootstrap("existing-admin", PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already exists");
        AdminUser admin = adminUserRepository.findByUsername("existing-admin").orElseThrow();
        assertThat(passwordEncoder.matches("the-original-password", admin.getPasswordHash())).isTrue();
    }
}
