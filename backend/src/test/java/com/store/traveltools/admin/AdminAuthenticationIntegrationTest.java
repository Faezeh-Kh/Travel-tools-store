package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.admin.dto.ChangePasswordRequest;

// The whole security setup working together, through the real filter chain, database and password encoder:
// CSRF on login/logout and admin requests, the JSON responses, session handling, and ending sessions.
// A client is modeled the way a browser behaves: it keeps the session and the XSRF-TOKEN cookie, and copies
// the cookie's value into the X-XSRF-TOKEN header. No test transaction: logins must really commit.
//
// AdminUserDetailsService is a spy that calls the real methods; one test uses it to run a password change at an
// exact point inside a login.
@SpringBootTest
@AutoConfigureMockMvc
class AdminAuthenticationIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-admin-password";
    private static final String NEW_PASSWORD = "a-brand-new-password";
    private static final String CSRF_COOKIE = "XSRF-TOKEN";
    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    @Autowired
    private MockMvcTester mockMvc;

    @Autowired
    private AdminUserRepository adminUserRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AdminUserService adminUserService;

    @MockitoSpyBean
    private AdminUserDetailsService adminUserDetailsService;

    // What a browser holds for the admin API: its session and its current CSRF token.
    private record Client(MockHttpSession session, String csrfToken) {
    }

    private static String uniqueUsername() {
        return "admin-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private AdminUser createAdmin(String username, String passwordHash, boolean enabled) {
        AdminUser admin = new AdminUser(username, passwordHash);
        admin.setEnabled(enabled);
        return adminUserRepository.save(admin);
    }

    private AdminUser createAdmin(String username) {
        return createAdmin(username, passwordEncoder.encode(PASSWORD), true);
    }

    // The last Set-Cookie for the name wins in a browser (a response may clear a cookie and then set it).
    private static Cookie lastCookie(MvcTestResult result, String name) {
        return Arrays.stream(result.getResponse().getCookies())
                .filter(cookie -> cookie.getName().equals(name))
                .reduce((first, second) -> second)
                .orElse(null);
    }

    private String fetchCsrfToken() {
        MvcTestResult result = mockMvc.get().uri("/api/admin/auth/csrf").exchange();
        assertThat(result).hasStatus(204);
        return lastCookie(result, CSRF_COOKIE).getValue();
    }

    private MvcTestResult loginRequest(String username, String password, String csrfToken, MockHttpSession session) {
        var request = mockMvc.post().uri("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", username)
                .param("password", password);
        if (csrfToken != null) {
            request = request.cookie(new Cookie(CSRF_COOKIE, csrfToken)).header(CSRF_HEADER, csrfToken);
        }
        if (session != null) {
            request = request.session(session);
        }
        return request.exchange();
    }

    private Client login(String username, String password) {
        MvcTestResult result = loginRequest(username, password, fetchCsrfToken(), null);
        assertThat(result).hasStatusOk();
        return new Client((MockHttpSession) result.getRequest().getSession(false),
                lastCookie(result, CSRF_COOKIE).getValue());
    }

    private MvcTestResult me(Client client) {
        return mockMvc.get().uri("/api/admin/auth/me").session(client.session()).exchange();
    }

    private MvcTestResult setEnabled(Client client, AdminUser target, boolean enabled) {
        return mockMvc.patch().uri("/api/admin/users/" + target.getId())
                .session(client.session())
                .cookie(new Cookie(CSRF_COOKIE, client.csrfToken())).header(CSRF_HEADER, client.csrfToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": %s}".formatted(enabled))
                .exchange();
    }

    private MvcTestResult changePassword(Client client, String currentPassword, String newPassword) {
        return mockMvc.put().uri("/api/admin/auth/password").session(client.session())
                .cookie(new Cookie(CSRF_COOKIE, client.csrfToken())).header(CSRF_HEADER, client.csrfToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\": \"%s\", \"newPassword\": \"%s\"}".formatted(currentPassword, newPassword))
                .exchange();
    }

    private long storedCredentialsVersion(String username) {
        return jdbcTemplate.queryForObject("SELECT credentials_version FROM admin_users WHERE username = ?",
                Long.class, username);
    }

    private void bumpCredentialsVersionInTheDatabase(String username) {
        jdbcTemplate.update("UPDATE admin_users SET credentials_version = credentials_version + 1 WHERE username = ?",
                username);
    }

    @Test
    void anonymousAdminRequest_isRejectedWith401Json_withoutCreatingASession() {
        MvcTestResult result = mockMvc.get().uri("/api/admin/users").exchange();

        assertThat(result).hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
    }

    @Test
    void csrfEndpoint_setsAScriptReadableStrictCookie() {
        MvcTestResult result = mockMvc.get().uri("/api/admin/auth/csrf").exchange();

        assertThat(result).hasStatus(204);
        Cookie cookie = lastCookie(result, CSRF_COOKIE);
        assertThat(cookie.getValue()).isNotBlank();
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Strict");
        assertThat(cookie.isHttpOnly()).isFalse();
        assertThat(cookie.getSecure()).isFalse(); // the local default; SESSION_COOKIE_SECURE=true turns it on
    }

    // CSRF protection and the XSRF-TOKEN cookie are limited to the admin API.
    @Test
    void storefrontEndpoints_needNoCsrfTokenAndGetNoCsrfCookie() {
        MvcTestResult categories = mockMvc.get().uri("/api/categories").exchange();
        assertThat(categories).hasStatusOk();
        assertThat(lastCookie(categories, CSRF_COOKIE)).isNull();

        // An invalid body, so the request is rejected by validation (400) - not by CSRF protection (403).
        MvcTestResult addToCart = mockMvc.post().uri("/api/cart/items")
                .contentType(MediaType.APPLICATION_JSON).content("{}").exchange();
        assertThat(addToCart).hasStatus(400).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void login_withoutCsrfToken_isRejectedAndDoesNotLogIn() {
        String username = uniqueUsername();
        createAdmin(username);

        MvcTestResult result = loginRequest(username, PASSWORD, null, null);

        assertThat(result).hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void login_succeeds_changesTheSessionId_andReplacesTheCsrfToken() {
        String username = uniqueUsername();
        createAdmin(username);
        String tokenBeforeLogin = fetchCsrfToken();
        // A session that existed before login, e.g. one an attacker planted in the victim's browser.
        MockHttpSession preLoginSession = new MockHttpSession(null, "pre-login-session");

        MvcTestResult result = loginRequest(username, PASSWORD, tokenBeforeLogin, preLoginSession);

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.username").isEqualTo(username);
        assertThat(preLoginSession.getId()).isNotEqualTo("pre-login-session");
        String tokenAfterLogin = lastCookie(result, CSRF_COOKIE).getValue();
        assertThat(tokenAfterLogin).isNotBlank().isNotEqualTo(tokenBeforeLogin);

        Client client = new Client(preLoginSession, tokenAfterLogin);
        assertThat(me(client)).hasStatusOk().bodyJson().extractingPath("$.username").isEqualTo(username);
        // The browser now holds the new cookie, so a header still carrying the old token no longer matches it.
        MvcTestResult withOldToken = mockMvc.post().uri("/api/admin/auth/logout").session(preLoginSession)
                .cookie(new Cookie(CSRF_COOKIE, tokenAfterLogin)).header(CSRF_HEADER, tokenBeforeLogin).exchange();
        assertThat(withOldToken).hasStatus(403);
    }

    @Test
    void login_usernameIsCaseInsensitive() {
        String username = uniqueUsername();
        createAdmin(username);

        assertThat(login(username.toUpperCase(), PASSWORD).session()).isNotNull();
    }

    // Wrong password, unknown username, disabled account and an over-long password all look the same.
    @Test
    void failedLogins_allGetTheSameResponse() {
        String username = uniqueUsername();
        createAdmin(username);
        String disabledUsername = uniqueUsername();
        createAdmin(disabledUsername, passwordEncoder.encode(PASSWORD), false);

        for (String[] attempt : new String[][] {
                {username, "not-the-password"},
                {uniqueUsername(), PASSWORD},
                {disabledUsername, PASSWORD},
                {username, "x".repeat(100)}}) {
            MvcTestResult result = loginRequest(attempt[0], attempt[1], fetchCsrfToken(), null);

            assertThat(result).hasStatus(401).bodyJson()
                    .extractingPath("$.code").isEqualTo("AUTHENTICATION_FAILED");
            assertThat(result).bodyJson().extractingPath("$.message").isEqualTo("Invalid username or password.");
        }
    }

    @Test
    void logout_requiresTheCsrfToken_thenEndsTheSession() {
        String username = uniqueUsername();
        createAdmin(username);
        Client client = login(username, PASSWORD);

        MvcTestResult withoutToken = mockMvc.post().uri("/api/admin/auth/logout").session(client.session()).exchange();
        assertThat(withoutToken).hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        assertThat(me(client)).hasStatusOk();

        MvcTestResult logout = mockMvc.post().uri("/api/admin/auth/logout").session(client.session())
                .cookie(new Cookie(CSRF_COOKIE, client.csrfToken())).header(CSRF_HEADER, client.csrfToken())
                .exchange();
        assertThat(logout).hasStatus(204);
        assertThat(me(client)).hasStatus(401);
    }

    @Test
    void stateChangingAdminRequest_withoutCsrfToken_isRejectedEvenWhenLoggedIn() {
        String username = uniqueUsername();
        createAdmin(username);
        Client client = login(username, PASSWORD);

        MvcTestResult result = mockMvc.post().uri("/api/admin/users").session(client.session())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\": \"%s\", \"password\": \"%s\", \"currentPassword\": \"%s\"}"
                        .formatted(uniqueUsername(), PASSWORD, PASSWORD))
                .exchange();

        assertThat(result).hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
    }

    // The delegating encoder treats a hash stored with another algorithm (here {noop}) as outdated; a
    // successful login re-hashes the password with the current one (bcrypt). The password stays the same, so no
    // session ends: neither the one logging in nor one that logged in before.
    @Test
    void login_upgradesAnOutdatedPasswordHash_withoutEndingAnySession() {
        String username = uniqueUsername();
        createAdmin(username, "{noop}" + PASSWORD, true);
        long versionBefore = storedCredentialsVersion(username);

        Client firstUpgrade = login(username, PASSWORD);
        assertThat(me(firstUpgrade)).hasStatusOk();

        // Outdated again while firstUpgrade's session exists; the next login upgrades it again.
        jdbcTemplate.update("UPDATE admin_users SET password_hash = ? WHERE username = ?", "{noop}" + PASSWORD,
                username);
        Client secondUpgrade = login(username, PASSWORD);

        String hash = adminUserRepository.findByUsername(username).orElseThrow().getPasswordHash();
        assertThat(hash).startsWith("{bcrypt}");
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();
        assertThat(storedCredentialsVersion(username)).isEqualTo(versionBefore);
        assertThat(me(secondUpgrade)).hasStatusOk();
        assertThat(me(firstUpgrade)).hasStatusOk();
    }

    @Test
    void disablingAnAdmin_endsTheirLoggedInSession() {
        String firstUsername = uniqueUsername();
        createAdmin(firstUsername);
        String secondUsername = uniqueUsername();
        AdminUser second = createAdmin(secondUsername);
        Client firstClient = login(firstUsername, PASSWORD);
        Client secondClient = login(secondUsername, PASSWORD);

        MvcTestResult disable = setEnabled(firstClient, second, false);

        assertThat(disable).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(false);
        assertThat(me(secondClient)).hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("SESSION_EXPIRED");
        assertThat(me(firstClient)).hasStatusOk();
    }

    // Re-enabling must not bring a session from before the disable back to life.
    @Test
    void reEnablingAnAdmin_doesNotReviveTheirOldSession() {
        String firstUsername = uniqueUsername();
        createAdmin(firstUsername);
        String secondUsername = uniqueUsername();
        AdminUser second = createAdmin(secondUsername);
        Client firstClient = login(firstUsername, PASSWORD);
        Client oldSecondClient = login(secondUsername, PASSWORD);

        assertThat(setEnabled(firstClient, second, false)).hasStatusOk();
        assertThat(setEnabled(firstClient, second, true)).hasStatusOk();

        assertThat(me(oldSecondClient)).hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("SESSION_EXPIRED");
        assertThat(me(login(secondUsername, PASSWORD))).hasStatusOk();
    }

    // The session check reads the database on every request, so a change made elsewhere - by another backend
    // instance, or one that committed while this session's login was still checking the old password - ends the
    // session just the same. Here the version is changed directly in the database.
    @Test
    void aSession_isRejectedOnceTheDatabaseHoldsANewerCredentialsVersion() {
        String username = uniqueUsername();
        createAdmin(username);
        Client client = login(username, PASSWORD);
        assertThat(me(client)).hasStatusOk();

        bumpCredentialsVersionInTheDatabase(username);

        assertThat(me(client)).hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("SESSION_EXPIRED");
    }

    // A browser still holding a rejected session must not be stuck: it can get a CSRF token, log out, and log in.
    @Test
    void aRejectedSession_canStillGetACsrfToken_logOut_andLogInAgain() {
        String username = uniqueUsername();
        createAdmin(username);
        Client client = login(username, PASSWORD);
        bumpCredentialsVersionInTheDatabase(username);

        MvcTestResult csrf = mockMvc.get().uri("/api/admin/auth/csrf").session(client.session()).exchange();
        assertThat(csrf).hasStatus(204);
        MvcTestResult logout = mockMvc.post().uri("/api/admin/auth/logout").session(client.session())
                .cookie(new Cookie(CSRF_COOKIE, client.csrfToken())).header(CSRF_HEADER, client.csrfToken())
                .exchange();
        assertThat(logout).hasStatus(204);
        assertThat(me(login(username, PASSWORD))).hasStatusOk();
    }

    @Test
    void changingThePassword_endsOtherSessions_keepsThisOne_andTheNewPasswordWorks() {
        String username = uniqueUsername();
        createAdmin(username);
        Client laptop = login(username, PASSWORD);
        Client phone = login(username, PASSWORD);

        MvcTestResult change = changePassword(laptop, PASSWORD, NEW_PASSWORD);

        assertThat(change).hasStatus(204);
        assertThat(me(laptop)).hasStatusOk();
        assertThat(me(phone)).hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("SESSION_EXPIRED");
        assertThat(loginRequest(username, PASSWORD, fetchCsrfToken(), null)).hasStatus(401);
        assertThat(login(username, NEW_PASSWORD).session()).isNotNull();
    }

    // A rejected change leaves everything as it was: the password, the credentials version, and every session.
    @Test
    void aRejectedPasswordChange_changesNothing() {
        String username = uniqueUsername();
        createAdmin(username);
        Client laptop = login(username, PASSWORD);
        Client phone = login(username, PASSWORD);
        long versionBefore = storedCredentialsVersion(username);

        MvcTestResult change = changePassword(laptop, "not-the-password", NEW_PASSWORD);

        assertThat(change).hasStatus(400).bodyJson().extractingPath("$.fieldErrors[0].field")
                .isEqualTo("currentPassword");
        assertThat(storedCredentialsVersion(username)).isEqualTo(versionBefore);
        assertThat(me(laptop)).hasStatusOk();
        assertThat(me(phone)).hasStatusOk();
        assertThat(loginRequest(username, NEW_PASSWORD, fetchCsrfToken(), null)).hasStatus(401);
        assertThat(login(username, PASSWORD).session()).isNotNull();
    }

    // The race the credentials version closes: a login reads the admin (the old hash and version), and a password
    // change commits before the login finishes. The login still succeeds - the password it checked was correct when
    // it read it - but its session holds the old version and is rejected on its first request. The spy runs the
    // change, in its own committed transaction, right after the login's read.
    @Test
    void aLoginThatReadTheOldPassword_beforeAPasswordChangeCommitted_getsARejectedSession() {
        String username = uniqueUsername();
        createAdmin(username);
        long versionBefore = storedCredentialsVersion(username);
        doAnswer(invocation -> {
            Object readByLogin = invocation.callRealMethod();
            CompletableFuture.runAsync(() -> adminUserService.changePassword(username,
                    new ChangePasswordRequest(PASSWORD, NEW_PASSWORD))).get(10, TimeUnit.SECONDS);
            return readByLogin;
        }).when(adminUserDetailsService).loadUserByUsername(username);

        Client client = login(username, PASSWORD);

        assertThat(storedCredentialsVersion(username)).isEqualTo(versionBefore + 1);
        assertThat(me(client)).hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("SESSION_EXPIRED");
    }

    // A preflight carries no cookies; it must be answered by CORS handling, not rejected as unauthenticated.
    @Test
    void corsPreflightForTheAdminApi_isAnsweredForTheConfiguredOriginOnly() {
        MvcTestResult allowed = mockMvc.options().uri("/api/admin/users")
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type, x-xsrf-token")
                .exchange();
        assertThat(allowed).hasStatusOk();
        assertThat(allowed.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
                .isEqualTo("http://localhost:3000");
        assertThat(allowed.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEqualTo("true");

        MvcTestResult disallowed = mockMvc.options().uri("/api/admin/users")
                .header(HttpHeaders.ORIGIN, "http://evil.example.com")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .exchange();
        assertThat(disallowed).hasStatus(403);
        assertThat(disallowed.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    }
}
