-- Increased whenever an admin's existing sessions must stop working: when their password changes and when they are
-- disabled. Each session remembers the version it logged in with, and every admin request compares it with this
-- column (see AdminSessionVersionFilter), so a session from before the change is rejected. Upgrading a stored hash to
-- a newer algorithm keeps the password the same and does not change the version.
ALTER TABLE admin_users
    ADD COLUMN credentials_version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_admin_users_credentials_version_non_negative CHECK (credentials_version >= 0);
