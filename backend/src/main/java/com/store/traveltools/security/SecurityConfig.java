package com.store.traveltools.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import com.store.traveltools.admin.AdminUserDetailsService;
import com.store.traveltools.common.CorsConfig;

import tools.jackson.databind.json.JsonMapper;

// Who may call what. The storefront API stays public and anonymous; everything under /api/admin requires a
// logged-in admin, except getting a CSRF token (needed before logging in) and the login itself.
//
// Admins log in with a server-side session (an HttpOnly JSESSIONID cookie), not a token: the backend can end
// a session at any time (logout, a disabled account, a password change), which a self-contained token such
// as a JWT can't offer without extra infrastructure. Ending sessions after a disable or password change is
// AdminSessionVersionFilter's job.
//
// Cookies are sent by the browser automatically, so a cookie-authenticated API needs CSRF protection: every
// state-changing /api/admin request - login and logout included - must carry the X-XSRF-TOKEN header with the
// value of the XSRF-TOKEN cookie. Another site can make the browser send cookies, but it can't read them, so
// it can't produce that header. The public cart/checkout endpoints are excluded: they act on an anonymous
// cart, not on an admin's authority, so CSRF protection would only add friction for them.
@Configuration
@Import(CorsConfig.class)
public class SecurityConfig {

    public static final String LOGIN_PATH = "/api/admin/auth/login";
    public static final String LOGOUT_PATH = "/api/admin/auth/logout";

    private static final String ADMIN_PATHS = "/api/admin/**";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityJsonResponses responses,
            AdminUserDetailsService adminUserDetailsService,
            @Value("${app.session-cookie.secure:false}") boolean secureCookies) throws Exception {
        RequestMatcher adminPaths = PathPatternRequestMatcher.pathPattern(ADMIN_PATHS);
        RequestMatcher csrfEndpoint = PathPatternRequestMatcher.pathPattern(HttpMethod.GET, "/api/admin/auth/csrf");
        RequestMatcher protectedAdminPaths = new AndRequestMatcher(adminPaths, new NegatedRequestMatcher(csrfEndpoint));
        // Readable by JavaScript (HttpOnly off) on purpose: the admin client has to copy it into the header.
        CookieCsrfTokenRepository csrfTokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokenRepository.setCookieCustomizer(cookie -> cookie.secure(secureCookies).sameSite("Strict"));

        http
                .cors(Customizer.withDefaults())
                // The plain request handler compares the header with the cookie value as is. Spring's alternative
                // (masking the token differently in every response, against the BREACH attack) only matters
                // when a token is written into HTML pages, which this API never does. It is also lazy: a token
                // is only created when something asks for it (GET /api/admin/auth/csrf, a successful login),
                // so public storefront responses don't get an XSRF-TOKEN cookie.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers(new NegatedRequestMatcher(adminPaths)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(protectedAdminPaths).hasRole("ADMIN")
                        .anyRequest().permitAll())
                // Spring's own login handling (form-encoded username/password), with JSON responses instead of
                // redirects. It also protects against session fixation: the session id changes on login.
                .formLogin(form -> form
                        .loginPage(LOGIN_PATH)
                        .successHandler(responses)
                        .failureHandler(responses))
                .logout(logout -> logout
                        .logoutUrl(LOGOUT_PATH)
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
                // Runs after login and logout and right before the authorization check, on the security context
                // loaded from the session. A browser holding a rejected session can still get a CSRF token, log
                // out, and log in again.
                .addFilterBefore(
                        new AdminSessionVersionFilter(protectedAdminPaths, adminUserDetailsService, responses),
                        AuthorizationFilter.class)
                // By default Spring stores a rejected request in a new session to replay it after login, which
                // an API doesn't need - and it would create sessions for anonymous callers.
                .requestCache(cache -> cache.disable())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(responses)
                        .accessDeniedHandler(responses));
        return http.build();
    }

    // Stores hashes as "{id}hash" and delegates to the algorithm named by the id (bcrypt for new hashes). A
    // future change of algorithm keeps existing hashes working, and they are re-hashed on the next login (see
    // AdminUserDetailsService.updatePassword).
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    SecurityJsonResponses securityJsonResponses(JsonMapper jsonMapper) {
        return new SecurityJsonResponses(jsonMapper);
    }
}
