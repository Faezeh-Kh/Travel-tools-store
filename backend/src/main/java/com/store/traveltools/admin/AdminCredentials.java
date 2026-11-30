package com.store.traveltools.admin;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

// The rules for admin usernames and passwords, in one place so the API requests and the bootstrap apply
// exactly the same ones.
public final class AdminCredentials {

    public static final String USERNAME_PATTERN = "[a-z0-9._-]{3,50}";

    public static final int MIN_PASSWORD_LENGTH = 12;

    // BCrypt only uses the first 72 bytes of a password, and Spring Security's BCryptPasswordEncoder
    // refuses longer input instead of silently ignoring the rest. The limit is in UTF-8 bytes, not
    // characters: a Persian letter takes 2 bytes, so 72 bytes is 36 Persian letters.
    public static final int MAX_PASSWORD_BYTES = 72;

    private static final Pattern USERNAME = Pattern.compile(USERNAME_PATTERN);

    private AdminCredentials() {
    }

    // Usernames are case-insensitive: they are stored and looked up in lowercase.
    public static String normalizeUsername(String username) {
        return username == null ? null : username.strip().toLowerCase(Locale.ROOT);
    }

    public static boolean isValidUsername(String normalizedUsername) {
        return normalizedUsername != null && USERNAME.matcher(normalizedUsername).matches();
    }

    // Empty when the password is acceptable, otherwise the reason it isn't (never containing the password).
    public static Optional<String> passwordProblem(String password) {
        if (password == null) {
            return Optional.of("Password is required.");
        }
        if (password.codePointCount(0, password.length()) < MIN_PASSWORD_LENGTH) {
            return Optional.of("Password must be at least %d characters long.".formatted(MIN_PASSWORD_LENGTH));
        }
        // Spaces inside a password are fine (passphrases); a password of nothing but whitespace is not.
        if (password.isBlank()) {
            return Optional.of("Password must not consist only of spaces.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            return Optional.of("Password must be at most %d bytes long (%d Latin or %d Persian characters)."
                    .formatted(MAX_PASSWORD_BYTES, MAX_PASSWORD_BYTES, MAX_PASSWORD_BYTES / 2));
        }
        return Optional.empty();
    }
}
