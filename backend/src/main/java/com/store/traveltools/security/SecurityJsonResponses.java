package com.store.traveltools.security;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfToken;

import com.store.traveltools.admin.AdminPrincipal;
import com.store.traveltools.admin.dto.CurrentAdminResponse;
import com.store.traveltools.common.dto.ErrorResponse;

import tools.jackson.databind.json.JsonMapper;

// Spring Security's own responses, rewritten as the API's JSON. Security failures are decided in servlet
// filters, before any controller runs, so GlobalExceptionHandler never sees them; without these handlers
// Spring would answer with redirects to a login page or with empty bodies.
public class SecurityJsonResponses implements AuthenticationEntryPoint, AccessDeniedHandler,
        AuthenticationSuccessHandler, AuthenticationFailureHandler {

    private final JsonMapper jsonMapper;

    public SecurityJsonResponses(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    // Login succeeded. The new session (its id changed on login) takes the credentials version the login read
    // with the password hash; AdminSessionVersionFilter checks it from now on. Any other principal can't occur, and
    // would leave the session without a version, which the filter rejects.
    //
    // The login also replaced the CSRF token (a token issued before login must not stay valid after it);
    // reading the new one here sends it to the client as the XSRF-TOKEN cookie right away.
    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        if (authentication.getPrincipal() instanceof AdminPrincipal principal) {
            AdminSessionVersionFilter.rememberCredentialsVersion(request.getSession(),
                    principal.getCredentialsVersion());
        }
        CsrfToken csrfToken = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        if (csrfToken != null) {
            csrfToken.getToken();
        }
        write(response, HttpStatus.OK, new CurrentAdminResponse(authentication.getName()));
    }

    // Login failed. Unknown username, wrong password and disabled account all get the same answer, so the
    // response doesn't reveal which usernames exist.
    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException exception) throws IOException {
        writeError(response, HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "Invalid username or password.");
    }

    // A protected endpoint was called without being logged in.
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException exception) throws IOException {
        writeError(response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required.");
    }

    // A missing/invalid CSRF token, or a logged-in user without the required role.
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
            AccessDeniedException exception) throws IOException {
        if (exception instanceof CsrfException) {
            writeError(response, HttpStatus.FORBIDDEN, "CSRF_INVALID", "Missing or invalid CSRF token.");
        } else {
            writeError(response, HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is denied.");
        }
    }

    // The session is no longer valid: the admin was disabled or the password changed since it logged in.
    void sessionEnded(HttpServletResponse response) throws IOException {
        writeError(response, HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "Your session has ended. Please log in again.");
    }

    private void writeError(HttpServletResponse response, HttpStatus status, String code, String message)
            throws IOException {
        write(response, status, new ErrorResponse(Instant.now(), status.value(), code, message, List.of()));
    }

    private void write(HttpServletResponse response, HttpStatus status, Object body) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        jsonMapper.writeValue(response.getOutputStream(), body);
    }
}
