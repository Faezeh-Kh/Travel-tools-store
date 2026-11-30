-- Administrators of the store. Usernames are stored lowercase (login is case-insensitive) and are unique.
-- password_hash holds the output of Spring Security's DelegatingPasswordEncoder, prefixed with the
-- algorithm id (e.g. "{bcrypt}$2a$10$..."), so the hashing algorithm can change without a schema change.
-- Admins are disabled, never deleted, so there is no delete path to protect against.
CREATE TABLE admin_users (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username      VARCHAR(50)  NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_admin_users_username UNIQUE (username),
    CONSTRAINT chk_admin_users_username_lowercase CHECK (username = lower(username))
);

-- Records that the one-time creation of the first admin (from the ADMIN_BOOTSTRAP_* settings) has
-- happened. It is a single row by construction (the primary key can only be 1). Its presence - not
-- whether any admin exists right now - is what stops the application from ever creating an admin on
-- its own again, even if every admin is later disabled or removed.
CREATE TABLE admin_bootstrap (
    id           SMALLINT    PRIMARY KEY DEFAULT 1,
    completed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_admin_bootstrap_single_row CHECK (id = 1)
);
