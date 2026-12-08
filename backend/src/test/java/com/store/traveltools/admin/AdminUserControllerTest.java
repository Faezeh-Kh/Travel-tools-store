package com.store.traveltools.admin;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.store.traveltools.admin.dto.AdminUserResponse;
import com.store.traveltools.admin.dto.CreateAdminUserRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.security.AdminSessionVersionFilter;
import com.store.traveltools.security.SecurityConfig;

// The HTTP contract of the admin user endpoints. The full login/CSRF/session flow is covered by
// AdminAuthenticationIntegrationTest; here @WithMockUser plus adminSession() stand in for a logged-in admin whose
// session is still current, and csrf() for a valid CSRF token.
@Import(SecurityConfig.class)
@WebMvcTest(AdminUserController.class)
class AdminUserControllerTest {

    private static final String PASSWORD = "a-long-admin-password";
    private static final String CURRENT_PASSWORD = "the-callers-own-password";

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

    private static String createBody(String username, String password, String currentPassword) {
        return "{\"username\": \"%s\", \"password\": \"%s\", \"currentPassword\": \"%s\"}"
                .formatted(username, password, currentPassword);
    }

    private static AdminUserResponse admin(long id, String username, boolean enabled) {
        return new AdminUserResponse(id, username, enabled, Instant.parse("2026-11-20T10:00:00Z"));
    }

    @Test
    void anonymousCaller_isRejectedWith401() {
        mockMvc.get().uri("/api/admin/users")
                .assertThat()
                .hasStatus(401)
                .bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
        verifyNoInteractions(adminUserService);
    }

    // Logged in, with a current session and a valid CSRF token, but without ROLE_ADMIN. Only admins can log in
    // today, so this guards the hasRole("ADMIN") rule for when another kind of user is added.
    @Test
    @WithMockUser(roles = "CUSTOMER")
    void loggedInCallerWithoutTheAdminRole_isRejectedWith403() {
        mockMvc.get().uri("/api/admin/users").session(adminSession())
                .assertThat()
                .hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
        mockMvc.post().uri("/api/admin/users").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("new-admin", PASSWORD, CURRENT_PASSWORD))
                .assertThat()
                .hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
        verifyNoInteractions(adminUserService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void listAdmins_returnsAdminsWithoutAnyPasswordField() {
        given(adminUserService.listAdmins()).willReturn(List.of(admin(1, "alice", true), admin(2, "bob", false)));

        var result = mockMvc.get().uri("/api/admin/users").session(adminSession()).exchange();

        result.assertThat().hasStatusOk().bodyJson().isLenientlyEqualTo("""
                [{"id": 1, "username": "alice", "enabled": true, "createdAt": "2026-11-20T10:00:00Z"},
                 {"id": 2, "username": "bob", "enabled": false}]
                """);
        result.assertThat().bodyText().doesNotContain("password");
    }

    @Test
    @WithMockUser(username = "alice", roles = "ADMIN")
    void createAdmin_returns201WithLocation_normalizesTheUsername_andPassesTheCaller() {
        given(adminUserService.createAdmin(any(), eq("alice"))).willReturn(admin(7, "new.admin", true));

        var result = mockMvc.post().uri("/api/admin/users").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(" New.Admin ", PASSWORD, CURRENT_PASSWORD))
                .exchange();

        result.assertThat().hasStatus(201).bodyJson().extractingPath("$.username").isEqualTo("new.admin");
        result.assertThat().headers().hasValue(HttpHeaders.LOCATION, "/api/admin/users/7");
        verify(adminUserService).createAdmin(new CreateAdminUserRequest("new.admin", PASSWORD, CURRENT_PASSWORD),
                "alice");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createAdmin_withoutTheCallersCurrentPassword_isRejectedBeforeTheService() {
        mockMvc.post().uri("/api/admin/users").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\": \"new-admin\", \"password\": \"%s\"}".formatted(PASSWORD))
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.fieldErrors[0].field").isEqualTo("currentPassword");
        verifyNoInteractions(adminUserService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createAdmin_wrongCurrentPassword_isAFieldError() {
        given(adminUserService.createAdmin(any(), anyString()))
                .willThrow(new FieldValidationException("currentPassword", "Current password is incorrect."));

        mockMvc.post().uri("/api/admin/users").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("new-admin", PASSWORD, "not-my-password"))
                .assertThat()
                .hasStatus(400)
                .bodyJson().isLenientlyEqualTo("""
                        {"code": "VALIDATION_ERROR",
                         "fieldErrors": [{"field": "currentPassword", "message": "Current password is incorrect."}]}
                        """);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createAdmin_withoutCsrfToken_isRejected() {
        mockMvc.post().uri("/api/admin/users").session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("new-admin", PASSWORD, CURRENT_PASSWORD))
                .assertThat()
                .hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        verifyNoInteractions(adminUserService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createAdmin_invalidUsernameAndPassword_returnFieldErrors() {
        mockMvc.post().uri("/api/admin/users").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("no spaces", "short", CURRENT_PASSWORD))
                .assertThat()
                .hasStatus(400)
                .bodyJson().isLenientlyEqualTo("""
                        {"code": "VALIDATION_ERROR", "fieldErrors": [
                          {"field": "password", "message": "Password must be at least 12 characters long."},
                          {"field": "username"}]}
                        """);
        verifyNoInteractions(adminUserService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createAdmin_takenUsername_returns409() {
        given(adminUserService.createAdmin(any(), anyString()))
                .willThrow(new ConflictException("An admin named bob already exists."));

        mockMvc.post().uri("/api/admin/users").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("bob", PASSWORD, CURRENT_PASSWORD))
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
    }

    // The unique constraint deciding between two simultaneous creations of the same username
    // (AdminUserConcurrencyTest): a controlled 409 that reveals no database details, not a 500.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createAdmin_losingASimultaneousCreation_returns409() {
        // Shaped like the real one: the PostgreSQL SQLException (SQL state 23505, unique violation) is the cause.
        given(adminUserService.createAdmin(any(), anyString())).willThrow(new DataIntegrityViolationException(
                "could not execute statement", new SQLException(
                        "duplicate key value violates unique constraint \"uq_admin_users_username\"", "23505")));

        var result = mockMvc.post().uri("/api/admin/users").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("bob", PASSWORD, CURRENT_PASSWORD))
                .exchange();

        result.assertThat().hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
        result.assertThat().bodyText().doesNotContain("uq_admin_users_username");
    }

    @Test
    @WithMockUser(username = "alice", roles = "ADMIN")
    void updateAdmin_passesTheLoggedInAdminToTheService() {
        given(adminUserService.setEnabled(2L, false, "alice")).willReturn(admin(2, "bob", false));

        mockMvc.patch().uri("/api/admin/users/2").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\": false}")
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.enabled").isEqualTo(false);
        verify(adminUserService).setEnabled(2L, false, "alice");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateAdmin_withoutEnabled_returns400() {
        mockMvc.patch().uri("/api/admin/users/2").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.fieldErrors[0].field").isEqualTo("enabled");
        verifyNoInteractions(adminUserService);
    }
}
