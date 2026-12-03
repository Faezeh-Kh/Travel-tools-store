package com.store.traveltools.product;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.store.traveltools.admin.AdminUserDetailsService;
import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.product.dto.AdminProductResponse;
import com.store.traveltools.product.dto.AdminProductSearchRequest;
import com.store.traveltools.product.dto.AdminProductSummaryResponse;
import com.store.traveltools.product.dto.AdminProductVariantResponse;
import com.store.traveltools.product.dto.ProductRequest;
import com.store.traveltools.security.AdminSessionVersionFilter;
import com.store.traveltools.security.SecurityConfig;

import tools.jackson.databind.json.JsonMapper;

// The HTTP contract of the admin product endpoints. @WithMockUser plus adminSession() stand in for a logged-in
// admin whose session is still current, and csrf() for a valid CSRF token; the real login flow is covered by
// AdminAuthenticationIntegrationTest.
@Import(SecurityConfig.class)
@WebMvcTest(AdminProductController.class)
class AdminProductControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    @Autowired
    private MockMvcTester mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @MockitoBean
    private AdminProductService adminProductService;

    @MockitoBean
    private AdminUserDetailsService adminUserDetailsService;

    @BeforeEach
    void everySessionIsCurrent() {
        given(adminUserDetailsService.isCurrent(anyString(), anyLong())).willReturn(true);
    }

    private static MockHttpSession adminSession() {
        MockHttpSession session = new MockHttpSession();
        AdminSessionVersionFilter.rememberCredentialsVersion(session, 0);
        return session;
    }

    // A valid request body; each validation case changes one field.
    private static Map<String, Object> validBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("categoryId", 4);
        body.put("name", "Lantern");
        body.put("slug", "lantern");
        body.put("shortDescription", "A bright lantern.");
        body.put("description", "A bright lantern for camping.");
        body.put("specifications", Map.of("weight", "300 g"));
        return body;
    }

    private static Map<String, Object> with(String field, Object value) {
        Map<String, Object> body = validBody();
        if (value == null) {
            body.remove(field);
        } else {
            body.put(field, value);
        }
        return body;
    }

    private String json(Object body) {
        return jsonMapper.writeValueAsString(body);
    }

    private static AdminProductResponse product(long id, boolean active) {
        return new AdminProductResponse(id, "Lantern", "lantern", "Short.", "Full.", 4L, "Lighting", true, List.of(),
                Map.of(), active, NOW, NOW,
                List.of(new AdminProductVariantResponse(9L, "LAN-1", Map.of(), new BigDecimal("10.00"), 3, false)));
    }

    @Test
    void anonymousCaller_isRejectedWith401() {
        mockMvc.get().uri("/api/admin/products")
                .assertThat()
                .hasStatus(401)
                .bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
        verifyNoInteractions(adminProductService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void listProducts_passesTheFilters_andReturnsAPage() {
        given(adminProductService.listProducts(any())).willReturn(new PageResponse<>(
                List.of(new AdminProductSummaryResponse(1L, "Lantern", "lantern", 4L, "Lighting", false, NOW)),
                1, 10, 11, 2));

        mockMvc.get().uri("/api/admin/products?categoryId=4&active=false&page=1&size=10").session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"items": [{"id": 1, "categoryId": 4, "active": false}], "page": 1, "totalElements": 11}
                        """);
        verify(adminProductService).listProducts(new AdminProductSearchRequest(4L, false, 1, 10));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void listProducts_withoutFilters_usesTheDefaults() {
        given(adminProductService.listProducts(any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.get().uri("/api/admin/products").session(adminSession()).assertThat().hasStatusOk();
        verify(adminProductService).listProducts(new AdminProductSearchRequest(null, null, 0, 20));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void listProducts_oversizedPage_returns400() {
        mockMvc.get().uri("/api/admin/products?size=101").session(adminSession())
                .assertThat()
                .hasStatus(400);
        verifyNoInteractions(adminProductService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getProduct_returnsItWithItsVariants() {
        given(adminProductService.getProduct(3L)).willReturn(product(3, false));

        mockMvc.get().uri("/api/admin/products/3").session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"id": 3, "active": false, "categoryId": 4, "categoryActive": true,
                         "variants": [{"id": 9, "sku": "LAN-1", "price": 10.00, "stockQuantity": 3, "active": false}]}
                        """);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getProduct_unknownId_returns404() {
        given(adminProductService.getProduct(99L)).willThrow(new NotFoundException("Product not found: 99"));

        mockMvc.get().uri("/api/admin/products/99").session(adminSession())
                .assertThat()
                .hasStatus(404)
                .bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createProduct_returns201WithLocation_andPassesTheNormalizedRequest() {
        given(adminProductService.createProduct(any())).willReturn(product(7, false));
        Map<String, Object> body = validBody();
        body.put("name", "  Lantern ");
        body.put("slug", " Camping-Lantern ");
        body.put("specifications", Map.of("weight", " 300 g "));

        var result = mockMvc.post().uri("/api/admin/products").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(body))
                .exchange();

        result.assertThat().hasStatus(201);
        result.assertThat().headers().hasValue(HttpHeaders.LOCATION, "/api/admin/products/7");
        verify(adminProductService).createProduct(new ProductRequest(4L, "Lantern", "camping-lantern",
                "A bright lantern.", "A bright lantern for camping.", Map.of("weight", "300 g")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createProduct_withoutSpecifications_meansNone() {
        given(adminProductService.createProduct(any())).willReturn(product(7, false));

        mockMvc.post().uri("/api/admin/products").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(with("specifications", null)))
                .assertThat()
                .hasStatus(201);
        verify(adminProductService).createProduct(new ProductRequest(4L, "Lantern", "lantern", "A bright lantern.",
                "A bright lantern for camping.", Map.of()));
    }

    // Each body breaks exactly one rule; the error must name that field.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createProduct_invalidFields_returnTheFieldError_withoutCallingTheService() {
        Map<String, Object> tooManySpecifications = IntStream.rangeClosed(1, 51).boxed()
                .collect(Collectors.toMap(i -> "key" + i, i -> "value"));
        Map<Map<String, Object>, String> invalidBodies = Map.of(
                with("categoryId", null), "categoryId",
                with("name", " "), "name",
                with("name", "x".repeat(201)), "name",
                with("slug", "Not A Slug!"), "slug",
                with("slug", "a".repeat(221)), "slug",
                with("shortDescription", "x".repeat(301)), "shortDescription",
                with("description", ""), "description",
                with("description", "x".repeat(5001)), "description",
                with("specifications", tooManySpecifications), "specifications");

        invalidBodies.forEach((invalid, field) ->
                mockMvc.post().uri("/api/admin/products").with(csrf().asHeader()).session(adminSession())
                        .contentType(MediaType.APPLICATION_JSON).content(json(invalid))
                        .assertThat()
                        .hasStatus(400)
                        .bodyJson().extractingPath("$.fieldErrors[*].field").asArray().containsExactly(field));
        verifyNoInteractions(adminProductService);
    }

    // Keys and values of the specifications are checked one by one. Keys are not trimmed but rejected with
    // whitespace at either end, so " weight" and "weight" can't silently merge into one entry.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createProduct_invalidSpecificationEntries_areRejected() {
        for (Map<String, String> specifications : List.of(
                Map.of("weight", " "),
                Collections.<String, String>singletonMap("weight", null),
                Map.of("weight", "x".repeat(501)),
                Map.of("k".repeat(101), "value"),
                Map.of(" ", "value"),
                Map.of(" weight", "1 kg"),
                Map.of("weight ", "1 kg"),
                Map.of(" weight", "1 kg", "weight", "2 kg"))) {
            mockMvc.post().uri("/api/admin/products").with(csrf().asHeader()).session(adminSession())
                    .contentType(MediaType.APPLICATION_JSON).content(json(with("specifications", specifications)))
                    .assertThat()
                    .hasStatus(400)
                    .bodyJson().extractingPath("$.fieldErrors[0].field").asString().startsWith("specifications");
        }
        verifyNoInteractions(adminProductService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createProduct_atTheLengthLimits_isAccepted() {
        given(adminProductService.createProduct(any())).willReturn(product(7, false));
        Map<String, Object> body = validBody();
        body.put("name", "x".repeat(200));
        body.put("slug", "a".repeat(220));
        body.put("shortDescription", "x".repeat(300));
        body.put("description", "x".repeat(5000));
        body.put("specifications", IntStream.rangeClosed(1, 50).boxed()
                .collect(Collectors.toMap(i -> "k".repeat(98) + i % 10 + i / 10, i -> "v".repeat(500))));

        mockMvc.post().uri("/api/admin/products").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(body))
                .assertThat()
                .hasStatus(201);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createProduct_takenSlug_returns409() {
        given(adminProductService.createProduct(any()))
                .willThrow(new ConflictException("Another product already uses the slug lantern."));

        mockMvc.post().uri("/api/admin/products").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(validBody()))
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createProduct_withoutCsrfToken_isRejected() {
        mockMvc.post().uri("/api/admin/products").session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(validBody()))
                .assertThat()
                .hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        verifyNoInteractions(adminProductService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateProduct_passesTheIdAndRequest() {
        given(adminProductService.updateProduct(eq(3L), any())).willReturn(product(3, true));

        mockMvc.put().uri("/api/admin/products/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(validBody()))
                .assertThat()
                .hasStatusOk();
        verify(adminProductService).updateProduct(3L, new ProductRequest(4L, "Lantern", "lantern",
                "A bright lantern.", "A bright lantern for camping.", Map.of("weight", "300 g")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateProduct_invalidBody_isRejectedBeforeTheService() {
        mockMvc.put().uri("/api/admin/products/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(with("categoryId", null)))
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.fieldErrors[*].field").asArray().containsExactly("categoryId");
        verifyNoInteractions(adminProductService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateProductStatus_passesTheIdAndFlag_andReturnsTheProduct() {
        given(adminProductService.setActive(3L, true)).willReturn(product(3, true));

        mockMvc.patch().uri("/api/admin/products/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\": true}")
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.active").isEqualTo(true);
        verify(adminProductService).setActive(3L, true);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateProductStatus_inactiveCategory_returns409() {
        given(adminProductService.setActive(3L, true))
                .willThrow(new ConflictException("Activate the product's category first."));

        mockMvc.patch().uri("/api/admin/products/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\": true}")
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.message").isEqualTo("Activate the product's category first.");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateProductStatus_withoutActive_returns400() {
        mockMvc.patch().uri("/api/admin/products/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{}")
                .assertThat()
                .hasStatus(400);
        verifyNoInteractions(adminProductService);
    }
}
