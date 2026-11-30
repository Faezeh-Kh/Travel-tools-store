package com.store.traveltools.common;

import java.util.List;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.store.traveltools.security.SecurityConfig;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;

// The admin API's authentication in the OpenAPI document. Login and logout are handled by Spring Security's
// filters, not by controllers, so springdoc can't discover them; they are described here by hand.
@Configuration
@SecurityScheme(name = OpenApiConfig.ADMIN_SESSION, type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.COOKIE,
        paramName = "JSESSIONID",
        description = "Session cookie set by POST " + SecurityConfig.LOGIN_PATH + ". State-changing admin requests "
                + "also need the X-XSRF-TOKEN header (see GET /api/admin/auth/csrf).")
public class OpenApiConfig {

    public static final String ADMIN_SESSION = "adminSession";

    // The tag springdoc derives from AdminAuthController, so login and logout are listed next to its endpoints.
    private static final String AUTH_TAG = "admin-auth-controller";

    @Bean
    OpenApiCustomizer adminLoginAndLogoutEndpoints() {
        return openApi -> {
            ObjectSchema credentials = new ObjectSchema();
            credentials.addProperty("username", new StringSchema());
            credentials.addProperty("password", new StringSchema().format("password"));
            credentials.setRequired(List.of("username", "password"));

            Operation login = new Operation()
                    .addTagsItem(AUTH_TAG)
                    .summary("Log in as an admin")
                    .description("Form-encoded, not JSON. Requires the X-XSRF-TOKEN header. On success, sets the "
                            + "session cookie and replaces the XSRF-TOKEN cookie; use the new value from then on.")
                    .requestBody(new RequestBody().required(true).content(new Content().addMediaType(
                            "application/x-www-form-urlencoded", new MediaType().schema(credentials))))
                    .responses(new ApiResponses()
                            .addApiResponse("200", new ApiResponse().description("Logged in; body: {username}"))
                            .addApiResponse("401", new ApiResponse().description(
                                    "AUTHENTICATION_FAILED: wrong username or password, or a disabled account"))
                            .addApiResponse("403", new ApiResponse().description("CSRF_INVALID")));

            Operation logout = new Operation()
                    .addTagsItem(AUTH_TAG)
                    .summary("Log out")
                    .description("Ends the session and clears the XSRF-TOKEN cookie. Requires the X-XSRF-TOKEN "
                            + "header.")
                    .responses(new ApiResponses()
                            .addApiResponse("204", new ApiResponse().description("Logged out"))
                            .addApiResponse("403", new ApiResponse().description("CSRF_INVALID")));

            openApi.path(SecurityConfig.LOGIN_PATH, new PathItem().post(login));
            openApi.path(SecurityConfig.LOGOUT_PATH, new PathItem().post(logout));
        };
    }
}
