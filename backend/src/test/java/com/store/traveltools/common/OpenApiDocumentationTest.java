package com.store.traveltools.common;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.store.traveltools.AbstractIntegrationTest;

// Login and logout are handled by Spring Security's filters, which springdoc can't discover, so OpenApiConfig
// describes them by hand. This keeps that description, and the admin authentication scheme, from silently
// disappearing from the published contract.
@SpringBootTest
@AutoConfigureMockMvc
class OpenApiDocumentationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvcTester mockMvc;

    @Test
    void documentsAdminAuthentication() {
        var json = mockMvc.get().uri("/v3/api-docs").assertThat().hasStatusOk().bodyJson();

        json.extractingPath("$.components.securitySchemes.adminSession.in").isEqualTo("cookie");
        json.extractingPath("$.components.securitySchemes.adminSession.name").isEqualTo("JSESSIONID");
        json.extractingPath("$.paths['/api/admin/auth/login'].post.requestBody.content")
                .asMap().containsOnlyKeys("application/x-www-form-urlencoded");
        json.extractingPath("$.paths['/api/admin/auth/logout'].post.responses").asMap().containsKey("204");
        json.extractingPath("$.paths['/api/admin/users'].get.security[0]").asMap().containsKey("adminSession");
        json.extractingPath("$.paths['/api/admin/categories'].post.security[0]").asMap().containsKey("adminSession");
        json.extractingPath("$.paths['/api/admin/products'].post.security[0]").asMap().containsKey("adminSession");
        json.extractingPath("$.paths['/api/admin/products/{productId}/variants'].post.security[0]").asMap()
                .containsKey("adminSession");
        json.extractingPath("$.paths['/api/admin/products/{productId}/images'].post.security[0]").asMap()
                .containsKey("adminSession");
        json.extractingPath("$.paths['/api/admin/products/{productId}/images'].post.requestBody.content").asMap()
                .containsOnlyKeys("multipart/form-data");
        json.extractingPath("$.paths['/api/admin/categories/{id}/image'].put.requestBody.content").asMap()
                .containsOnlyKeys("multipart/form-data");
        json.extractingPath("$.paths['/api/admin/orders'].get.security[0]").asMap().containsKey("adminSession");
    }
}
