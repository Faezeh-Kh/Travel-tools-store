package com.store.traveltools.security;

import java.io.IOException;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import com.store.traveltools.admin.AdminUserDetailsService;

// Ends sessions that logged in before a password change or before the admin was disabled. Each session remembers
// the credentials version its login read (together with the password hash it checked); every logged-in admin
// request compares it with the database, and a mismatch is answered with 401 SESSION_EXPIRED.
//
// The database is the only source of truth, so this works with any number of backend instances, and it also
// closes the race of a login that checked the old password while a change was committing: that session holds the
// old version. It runs before authorization; a request that has already passed it is not cancelled by a change
// that commits while it runs.
//
// A rejected session is left in place rather than invalidated, because the request that changed the password may
// still be running in it and about to store the new version. It can't do anything else: the version never goes
// back, so it is rejected until it times out or logs out.
//
// Created in SecurityConfig, not a @Component: Spring Boot would also register a Filter bean for every request,
// outside the security chain.
public class AdminSessionVersionFilter extends OncePerRequestFilter {

    private static final String SESSION_ATTRIBUTE = AdminSessionVersionFilter.class.getName() + ".CREDENTIALS_VERSION";

    private final RequestMatcher adminPaths;
    private final AdminUserDetailsService adminUserDetailsService;
    private final SecurityJsonResponses responses;

    public AdminSessionVersionFilter(RequestMatcher adminPaths, AdminUserDetailsService adminUserDetailsService,
            SecurityJsonResponses responses) {
        this.adminPaths = adminPaths;
        this.adminUserDetailsService = adminUserDetailsService;
        this.responses = responses;
    }

    // Called by a login (with the version it read) and by a password change (with the new one). The stored version
    // only ever moves forward: two password changes from the same session commit one after the other (row lock),
    // but their responses can store their versions in either order, and the older one must not overwrite the newer.
    //
    // The session holds an AtomicLong so that "keep the larger" is one atomic step. Only a login creates it, and a
    // login always writes into a brand-new session (the id changes on login), so creating it never races; a
    // password change always finds it, because the filter only lets sessions that have one through.
    public static void rememberCredentialsVersion(HttpSession session, long credentialsVersion) {
        if (session.getAttribute(SESSION_ATTRIBUTE) instanceof AtomicLong stored) {
            stored.accumulateAndGet(credentialsVersion, Math::max);
        } else {
            session.setAttribute(SESSION_ATTRIBUTE, new AtomicLong(credentialsVersion));
        }
    }

    // Empty for a session that no login gave a version.
    public static OptionalLong credentialsVersion(HttpSession session) {
        return session.getAttribute(SESSION_ATTRIBUTE) instanceof AtomicLong stored
                ? OptionalLong.of(stored.get())
                : OptionalLong.empty();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !adminPaths.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken) {
            // Not logged in: authorization decides (401 for a protected endpoint).
            chain.doFilter(request, response);
            return;
        }
        HttpSession session = request.getSession(false);
        OptionalLong version = session == null ? OptionalLong.empty() : credentialsVersion(session);
        // A session without a version can't be checked, so it is rejected as well.
        if (version.isPresent() && adminUserDetailsService.isCurrent(authentication.getName(), version.getAsLong())) {
            chain.doFilter(request, response);
            return;
        }
        SecurityContextHolder.clearContext();
        responses.sessionEnded(response);
    }
}
