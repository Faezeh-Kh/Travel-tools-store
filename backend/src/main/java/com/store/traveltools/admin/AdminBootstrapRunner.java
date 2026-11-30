package com.store.traveltools.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

// Runs the one-time admin bootstrap when the application starts, after Flyway has migrated the database.
// Kept separate from AdminBootstrapService so the bootstrap runs through Spring's transactional proxy (a
// call from inside the same class would skip it) and can be tested without restarting the application.
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private final AdminBootstrapService bootstrapService;
    private final String username;
    private final String password;

    public AdminBootstrapRunner(AdminBootstrapService bootstrapService,
            @Value("${app.admin-bootstrap.username:}") String username,
            @Value("${app.admin-bootstrap.password:}") String password) {
        this.bootstrapService = bootstrapService;
        this.username = username;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        switch (bootstrapService.bootstrap(username, password)) {
            case CREATED -> log.warn("Created the first admin account '{}'. Log in, change its password, then remove "
                    + "ADMIN_BOOTSTRAP_USERNAME and ADMIN_BOOTSTRAP_PASSWORD from the environment.",
                    AdminCredentials.normalizeUsername(username));
            case ALREADY_COMPLETED -> log.warn("The first admin was already created, so ADMIN_BOOTSTRAP_USERNAME and "
                    + "ADMIN_BOOTSTRAP_PASSWORD are ignored. Remove them from the environment.");
            case NOT_CONFIGURED -> log.warn("No admin account has been set up yet. Set ADMIN_BOOTSTRAP_USERNAME and "
                    + "ADMIN_BOOTSTRAP_PASSWORD once to create the first one.");
            case NOTHING_TO_DO -> {
                // The normal state after setup.
            }
        }
    }
}
