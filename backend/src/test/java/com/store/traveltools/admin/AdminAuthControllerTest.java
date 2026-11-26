package com.store.traveltools.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.store.traveltools.admin.dto.ChangePasswordRequest;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.security.AdminSessionVersionFilter;
import com.store.traveltools.security.SecurityConfig;

// @WithMockUser plus adminSession() stand in for a logged-in admin whose session is still current; the session
// version check against the database is covered by AdminAuthenticationIntegrationTest.
@Import(SecurityConfig.class)
@WebMvcTest(AdminAuthController.class)
class AdminAuthControllerTest {

    private static final String CHANGE_BODY = """
            {"currentPassword": "the-current-password", "newPassword": "a-brand-new-password"}
            """;

    @Autowired
    private MockMvcTester mockMvc;

    @MockitoBean
    private AdminUserService adminUserService;

    @MockitoBean
    private AdminUserDetailsService adminUserDetailsService;

    @BeforeEach
    void everySessionIsCurrent() {
        given(adminUserDetailsService.isCurrent(anyString(), anyLong())).willReturn(true);
    }

    // A session as a login leaves it: holding the credentials version it logged in with.
    private static MockHttpSession adminSession() {
        MockHttpSession session = new MockHttpSession();
        AdminSessionVersionFilter.rememberCredentialsVersion(session, 0);
        return session;
    }

    // The cookie itself is checked in AdminAuthenticationIntegrationTest: in this class, the csrf() test helper
    // replaces the CSRF filter's token store for the shared test context, so it isn't the real one here.
    @Test
    void csrf_isAvailableWithoutLoggingIn_andIsNeverCached() {
        var result = mockMvc.get().uri("/api/admin/auth/csrf").exchange();

        result.assertThat().hasStatus(204);
        result.assertThat().headers().hasValue(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    @Test
    void me_requiresLogin() {
        mockMvc.get().uri("/api/admin/auth/me").assertThat().hasStatus(401);
    }

    @Test
    @WithMockUser(username = "alice", roles = "ADMIN")
    void me_returnsTheLoggedInAdmin() {
        mockMvc.get().uri("/api/admin/auth/me").session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isEqualTo("{\"username\": \"alice\"}");
    }

    // A login always stores a version; a session without one can't be checked and must not be trusted.
    @Test
    @WithMockUser(roles = "ADMIN")
    void loggedInSessionWithoutACredentialsVersion_isRejected() {
        mockMvc.get().uri("/api/admin/auth/me").session(new MockHttpSession())
                .assertThat()
                .hasStatus(401)
                .bodyJson().extractingPath("$.code").isEqualTo("SESSION_EXPIRED");
    }

    // The new version returned by the service is stored in this session, so the session passes the next check.
    @Test
    @WithMockUser(username = "alice", roles = "ADMIN")
    void changePassword_passesTheAdminToTheService_andKeepsThisSessionCurrent() {
        given(adminUserService.changePassword(anyString(), any())).willReturn(5L);
        given(adminUserDetailsService.isCurrent(anyString(), anyLong())).willReturn(false);
        given(adminUserDetailsService.isCurrent("alice", 0L)).willReturn(true);
        MockHttpSession session = adminSession();

        mockMvc.put().uri("/api/admin/auth/password").with(csrf().asHeader()).session(session)
                .contentType(MediaType.APPLICATION_JSON).content(CHANGE_BODY)
                .assertThat()
                .hasStatus(204);

        verify(adminUserService).changePassword("alice",
                new ChangePasswordRequest("the-current-password", "a-brand-new-password"));
        given(adminUserDetailsService.isCurrent("alice", 0L)).willReturn(false);
        given(adminUserDetailsService.isCurrent("alice", 5L)).willReturn(true);
        mockMvc.get().uri("/api/admin/auth/me").session(session).assertThat().hasStatusOk();
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void changePassword_wrongCurrentPassword_isAFieldError() {
        given(adminUserService.changePassword(anyString(), any()))
                .willThrow(new FieldValidationException("currentPassword", "Current password is incorrect."));

        mockMvc.put().uri("/api/admin/auth/password").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(CHANGE_BODY)
                .assertThat()
                .hasStatus(400)
                .bodyJson().isLenientlyEqualTo("""
                        {"code": "VALIDATION_ERROR",
                         "fieldErrors": [{"field": "currentPassword", "message": "Current password is incorrect."}]}
                        """);
    }

    // 73 bytes: one over BCrypt's limit (see AdminCredentials).
    @Test
    @WithMockUser(roles = "ADMIN")
    void changePassword_newPasswordOverTheByteLimit_isRejectedBeforeTheService() {
        mockMvc.put().uri("/api/admin/auth/password").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\": \"the-current-password\", \"newPassword\": \"%s\"}"
                        .formatted("a".repeat(73)))
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.fieldErrors[0].field").isEqualTo("newPassword");
        verifyNoInteractions(adminUserService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void changePassword_withoutCsrfToken_isRejected() {
        mockMvc.put().uri("/api/admin/auth/password").session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(CHANGE_BODY)
                .assertThat()
                .hasStatus(403);
        verifyNoInteractions(adminUserService);
    }

    // Separate context so app.session-cookie.secure can be switched on, as behind HTTPS. No test in this context
    // uses csrf(), so the real cookie repository answers.
    @Nested
    @TestPropertySource(properties = "app.session-cookie.secure=true")
    class WithSecureCookiesEnabled {

        @Test
        void csrfCookie_isMarkedSecure() {
            Cookie cookie = mockMvc.get().uri("/api/admin/auth/csrf").exchange().getResponse().getCookie("XSRF-TOKEN");

            assertThat(cookie).isNotNull();
            assertThat(cookie.getSecure()).isTrue();
        }
    }
}
