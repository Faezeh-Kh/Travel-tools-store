package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.client.RestClient;

import com.store.traveltools.AbstractIntegrationTest;

// The JSESSIONID cookie is written by the servlet container (Tomcat) from the server.servlet.session.cookie.*
// settings, so MockMvc, which has no container, can't show its attributes. This test logs in over real HTTP
// against the embedded server, with Secure switched on as in production behind HTTPS.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.session-cookie.secure=true")
class AdminSessionCookieTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-admin-password";

    @LocalServerPort
    private int port;

    @Autowired
    private AdminUserRepository adminUserRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    // The Set-Cookie header for the named cookie, as sent on the wire.
    private static String setCookie(ResponseEntity<?> response, String name) {
        List<String> cookies = response.getHeaders().getOrDefault(HttpHeaders.SET_COOKIE, List.of());
        return cookies.stream().filter(cookie -> cookie.startsWith(name + "=")).reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("No " + name + " cookie in " + cookies));
    }

    private static String value(String setCookie) {
        return setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));
    }

    @Test
    void theSessionCookie_isHttpOnly_strict_andSecure() {
        String username = "admin-" + UUID.randomUUID().toString().substring(0, 8);
        adminUserRepository.save(new AdminUser(username, passwordEncoder.encode(PASSWORD)));
        RestClient client = RestClient.create("http://localhost:" + port);

        String csrfToken = value(setCookie(
                client.get().uri("/api/admin/auth/csrf").retrieve().toBodilessEntity(), "XSRF-TOKEN"));
        ResponseEntity<String> login = client.post().uri("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header(HttpHeaders.COOKIE, "XSRF-TOKEN=" + csrfToken)
                .header("X-XSRF-TOKEN", csrfToken)
                .body("username=" + username + "&password=" + PASSWORD)
                .retrieve().toEntity(String.class);

        assertThat(login.getStatusCode().value()).isEqualTo(200);
        String sessionCookie = setCookie(login, "JSESSIONID");
        assertThat(sessionCookie).containsIgnoringCase("; HttpOnly").containsIgnoringCase("; Secure")
                .containsIgnoringCase("; SameSite=Strict");
    }
}
