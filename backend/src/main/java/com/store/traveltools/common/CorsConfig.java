package com.store.traveltools.common;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

// Browser requests from the frontend's origin to the API (the cart, checkout, and the admin API) - in local
// development the frontend and the backend run on different origins. allowedOrigins takes an explicit
// configured origin rather than "*" - required anyway, since a wildcard origin is incompatible with
// credentialed requests (the cart and session cookies) per the CORS spec.
//
// Exposed as a CorsConfigurationSource bean, which Spring Security's CORS filter applies (see SecurityConfig).
// It has to be handled there, before the security checks: a CORS preflight request carries no cookies, so
// for an admin endpoint it would otherwise be rejected as unauthenticated.
@Configuration
public class CorsConfig {

    @Bean
    CorsConfigurationSource corsConfigurationSource(@Value("${app.cors.allowed-origin}") String allowedOrigin) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of(allowedOrigin));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
        // Content-Type for JSON bodies; X-XSRF-TOKEN carries the admin API's CSRF token.
        configuration.setAllowedHeaders(List.of("Content-Type", "X-XSRF-TOKEN"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(1800L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }
}
