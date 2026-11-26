package com.store.traveltools.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.OptionalLong;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

// The session's stored credentials version. The filter's checks against the database are covered by
// AdminAuthenticationIntegrationTest.
class AdminSessionVersionFilterTest {

    @Test
    void aSessionWithoutALogin_hasNoVersion() {
        assertThat(AdminSessionVersionFilter.credentialsVersion(new MockHttpSession())).isEmpty();
    }

    // Two password changes of the same session commit as versions 1 and 2, but their responses may store them in
    // the opposite order. The session must end up at 2, or it would be rejected although it is current.
    @Test
    void theStoredVersion_neverMovesBackwards() {
        MockHttpSession session = new MockHttpSession();
        AdminSessionVersionFilter.rememberCredentialsVersion(session, 0);

        AdminSessionVersionFilter.rememberCredentialsVersion(session, 2);
        AdminSessionVersionFilter.rememberCredentialsVersion(session, 1);

        assertThat(AdminSessionVersionFilter.credentialsVersion(session)).isEqualTo(OptionalLong.of(2));
    }

    // Many concurrent updates of the same session: whatever the interleaving, the largest version wins.
    @Test
    void concurrentUpdates_keepTheLargestVersion() throws Exception {
        MockHttpSession session = new MockHttpSession();
        AdminSessionVersionFilter.rememberCredentialsVersion(session, 0);
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            Future<?>[] updates = new Future<?>[threads];
            for (int i = 0; i < threads; i++) {
                long version = i + 1;
                updates[i] = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    AdminSessionVersionFilter.rememberCredentialsVersion(session, version);
                    return null;
                });
            }
            for (Future<?> update : updates) {
                update.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(AdminSessionVersionFilter.credentialsVersion(session)).isEqualTo(OptionalLong.of(threads));
    }
}
