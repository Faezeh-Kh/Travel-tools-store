package com.store.traveltools;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Deliberately does not use {@code @Testcontainers}/{@code @Container}: those annotations stop the
 * container in each test class's {@code afterAll}, which breaks it for every other test class that
 * shares this static field and whose Spring context (cached by identical {@code @DataJpaTest} config)
 * keeps pointing at the now-dead container's port. Starting it once here and never stopping it — the
 * documented Testcontainers "singleton container" pattern — keeps one Postgres instance alive for the
 * whole test run; Ryuk (Testcontainers' own reaper container) removes it once the JVM exits.
 */
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    // Uploaded images go to a temporary directory of this test run, never to the working copy's backend/data.
    protected static final Path MEDIA_DIR = createMediaDirectory();

    static {
        postgres.start();
    }

    @DynamicPropertySource
    static void mediaDirectory(DynamicPropertyRegistry registry) {
        registry.add("app.media.dir", MEDIA_DIR::toString);
    }

    private static Path createMediaDirectory() {
        try {
            Path directory = Files.createTempDirectory("traveltools-media-");
            // Shared by all test classes, like the database container, so it is removed when the test run ends.
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    FileSystemUtils.deleteRecursively(directory);
                } catch (IOException e) {
                    System.err.println("Could not delete " + directory + ": " + e);
                }
            }));
            return directory;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
