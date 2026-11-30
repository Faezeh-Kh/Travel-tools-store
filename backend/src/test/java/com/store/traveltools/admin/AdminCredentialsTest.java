package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdminCredentialsTest {

    @Test
    void password_lengthIsCountedInCharactersWithAMinimumOf12() {
        assertThat(AdminCredentials.passwordProblem("a".repeat(11))).isPresent();
        assertThat(AdminCredentials.passwordProblem("a".repeat(12))).isEmpty();
        // 12 emoji are 24 Java chars but 12 characters (code points): accepted.
        assertThat(AdminCredentials.passwordProblem("😀".repeat(11))).isPresent();
        assertThat(AdminCredentials.passwordProblem("😀".repeat(12))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"            ", "\t\t\t\t\t\t\t\t\t\t\t\t", "      \n     \t"})
    void password_ofOnlyWhitespace_isRejected(String password) {
        assertThat(AdminCredentials.passwordProblem(password)).hasValue("Password must not consist only of spaces.");
    }

    // Passphrases are fine: only a password with nothing but whitespace is rejected.
    @Test
    void password_withSpacesBetweenWords_isAccepted() {
        assertThat(AdminCredentials.passwordProblem("correct horse battery")).isEmpty();
        assertThat(AdminCredentials.passwordProblem("  padded password  ")).isEmpty();
    }

    // BCrypt's 72-byte limit is in UTF-8 bytes: a Persian letter takes two.
    @Test
    void password_isLimitedTo72Utf8Bytes() {
        assertThat(AdminCredentials.passwordProblem("a".repeat(72))).isEmpty();
        assertThat(AdminCredentials.passwordProblem("a".repeat(73))).isPresent();
        assertThat(AdminCredentials.passwordProblem("س".repeat(36))).isEmpty();
        assertThat(AdminCredentials.passwordProblem("س".repeat(37))).isPresent();
    }

    @Test
    void passwordProblem_neverContainsThePassword() {
        String tooShort = "secret-1";
        String tooLong = "x".repeat(80);

        assertThat(AdminCredentials.passwordProblem(tooShort)).get().asString().doesNotContain(tooShort);
        assertThat(AdminCredentials.passwordProblem(tooLong)).get().asString().doesNotContain(tooLong);
    }

    @Test
    void normalizeUsername_stripsAndLowercases() {
        assertThat(AdminCredentials.normalizeUsername("  Faezeh.Admin ")).isEqualTo("faezeh.admin");
        assertThat(AdminCredentials.normalizeUsername(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "admin_1", "first.last", "a-b-c", "exactly-fifty-characters-long-username-01234567890"})
    void isValidUsername_acceptsLowercaseLettersDigitsAndSeparators(String username) {
        assertThat(AdminCredentials.isValidUsername(username)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "Admin", "has space", "علی", "semi;colon", ""})
    void isValidUsername_rejectsEverythingElse(String username) {
        assertThat(AdminCredentials.isValidUsername(username)).isFalse();
        assertThat(AdminCredentials.isValidUsername("x".repeat(51))).isFalse();
        assertThat(AdminCredentials.isValidUsername(null)).isFalse();
    }
}
