package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.HeldTransaction;
import com.store.traveltools.admin.AdminBootstrapService.Outcome;

// Two backend instances starting at the same moment, both with the bootstrap settings. No test transaction: each
// bootstrap runs in its own, independently committing transaction, as on two instances. The bootstrap marker is
// restored to its state before the test afterwards.
@SpringBootTest
class AdminBootstrapConcurrencyTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-bootstrap-password";

    @Autowired
    private AdminBootstrapService bootstrapService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private boolean markerExistedBefore;

    @BeforeEach
    void startWithoutABootstrapMarker() {
        markerExistedBefore = markerCount() > 0;
        jdbcTemplate.update("DELETE FROM admin_bootstrap");
    }

    @AfterEach
    void restoreTheBootstrapMarker() {
        jdbcTemplate.update("DELETE FROM admin_bootstrap");
        if (markerExistedBefore) {
            jdbcTemplate.update("INSERT INTO admin_bootstrap (id) VALUES (1)");
        }
    }

    private int markerCount() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM admin_bootstrap", Integer.class);
    }

    // Both see no marker yet. The first claims it and creates the admin but hasn't committed; the second's claim
    // waits for it, then inserts nothing, so it creates no second admin.
    @Test
    void twoSimultaneousBootstraps_createOneAdminAndOneMarker() throws Exception {
        String username = "admin-" + UUID.randomUUID().toString().substring(0, 8);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<Outcome> first = HeldTransaction.start(transactionManager, jdbcTemplate,
                        () -> bootstrapService.bootstrap(username, PASSWORD))) {
            Future<Outcome> second = executor.submit(() -> bootstrapService.bootstrap(username, PASSWORD));
            first.awaitAnotherTransactionBlocked();

            assertThat(first.commit()).isEqualTo(Outcome.CREATED);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(Outcome.ALREADY_COMPLETED);
        }

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM admin_users WHERE username = ?",
                Integer.class, username)).isEqualTo(1);
        assertThat(markerCount()).isEqualTo(1);
    }
}
