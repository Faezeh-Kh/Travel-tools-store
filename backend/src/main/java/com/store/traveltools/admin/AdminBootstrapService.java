package com.store.traveltools.admin;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Creates the very first admin, once. Every admin endpoint requires a logged-in admin, so the first one
// can't be created through the API; it comes from the ADMIN_BOOTSTRAP_USERNAME/ADMIN_BOOTSTRAP_PASSWORD
// settings instead (read by AdminBootstrapRunner at startup).
//
// "Once" is recorded in the admin_bootstrap table, not inferred from whether an admin exists. If every admin
// is later disabled or removed on purpose, a restart must not quietly create one again from settings that
// may still be lying around (possibly with an old, leaked password).
@Service
public class AdminBootstrapService {

    public enum Outcome {
        // The settings were given and the first admin was created.
        CREATED,
        // One or both settings were given, but the bootstrap had already happened, so they were ignored.
        ALREADY_COMPLETED,
        // No settings and no bootstrap yet: the store has no way to log in until one is configured.
        NOT_CONFIGURED,
        // No settings, and the bootstrap had already happened: the normal state after setup.
        NOTHING_TO_DO
    }

    private final AdminUserRepository adminUserRepository;
    private final PasswordEncoder passwordEncoder;
    private final JdbcClient jdbcClient;

    public AdminBootstrapService(AdminUserRepository adminUserRepository, PasswordEncoder passwordEncoder,
            JdbcClient jdbcClient) {
        this.adminUserRepository = adminUserRepository;
        this.passwordEncoder = passwordEncoder;
        this.jdbcClient = jdbcClient;
    }

    // Before the first admin exists, invalid settings throw IllegalStateException, which stops the application
    // from starting: a typo in the setup should be noticed, not silently skipped. Afterwards the settings are
    // ignored whatever they contain (a warning asks to remove them), so cleaning them up one at a time can't
    // stop the application. No message ever contains the password.
    @Transactional
    public Outcome bootstrap(String username, String password) {
        boolean hasUsername = username != null && !username.isBlank();
        boolean hasPassword = password != null && !password.isEmpty();
        if (isCompleted()) {
            return hasUsername || hasPassword ? Outcome.ALREADY_COMPLETED : Outcome.NOTHING_TO_DO;
        }
        if (!hasUsername && !hasPassword) {
            return Outcome.NOT_CONFIGURED;
        }
        if (hasUsername != hasPassword) {
            throw new IllegalStateException(
                    "Set both ADMIN_BOOTSTRAP_USERNAME and ADMIN_BOOTSTRAP_PASSWORD, or neither.");
        }

        String normalizedUsername = AdminCredentials.normalizeUsername(username);
        if (!AdminCredentials.isValidUsername(normalizedUsername)) {
            throw new IllegalStateException("ADMIN_BOOTSTRAP_USERNAME must be 3-50 characters: letters, digits, "
                    + "'.', '_' or '-'.");
        }
        AdminCredentials.passwordProblem(password).ifPresent(problem -> {
            throw new IllegalStateException("ADMIN_BOOTSTRAP_PASSWORD is not acceptable: " + problem);
        });

        // Claims the bootstrap. If two instances start at the same moment, the second one's insert waits for
        // the first one's transaction and then inserts nothing, so only one of them creates the admin.
        int claimed = jdbcClient.sql("INSERT INTO admin_bootstrap (id) VALUES (1) ON CONFLICT (id) DO NOTHING")
                .update();
        if (claimed == 0) {
            return Outcome.ALREADY_COMPLETED;
        }
        // Possible only after the marker row was deleted by hand (the documented recovery step) while this
        // admin still exists. Failing here also rolls back the marker insert above.
        if (adminUserRepository.existsByUsername(normalizedUsername)) {
            throw new IllegalStateException("An admin named %s already exists; choose another ADMIN_BOOTSTRAP_USERNAME."
                    .formatted(normalizedUsername));
        }
        adminUserRepository.save(new AdminUser(normalizedUsername, passwordEncoder.encode(password)));
        return Outcome.CREATED;
    }

    private boolean isCompleted() {
        return jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM admin_bootstrap)").query(Boolean.class).single();
    }
}
