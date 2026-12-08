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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.product.dto.AdminProductVariantResponse;
import com.store.traveltools.product.dto.CreateVariantRequest;
import com.store.traveltools.product.dto.VariantRequest;
import com.store.traveltools.security.AdminSessionVersionFilter;
import com.store.traveltools.security.SecurityConfig;

import tools.jackson.databind.json.JsonMapper;

// The HTTP contract of the admin variant endpoints. @WithMockUser plus adminSession() stand in for a logged-in
// admin whose session is still current, and csrf() for a valid CSRF token; the real login flow is covered by
// AdminAuthenticationIntegrationTest.
@Import(SecurityConfig.class)
@WebMvcTest(AdminVariantController.class)
class AdminVariantControllerTest {

    private static final String VARIANTS = "/api/admin/products/4/variants";

    @Autowired
    private MockMvcTester mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @MockitoBean
    private AdminVariantService adminVariantService;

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

    // A valid create body; each validation case changes one field.
    private static Map<String, Object> validBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sku", "LAN-GRN");
        body.put("attributes", Map.of("color", "green"));
        body.put("price", new BigDecimal("25.50"));
        body.put("stockQuantity", 7);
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

    private static AdminProductVariantResponse variant(long id, int stock, boolean active) {
        return new AdminProductVariantResponse(id, "LAN-GRN", Map.of("color", "green"), new BigDecimal("25.50"),
                stock, active);
    }

    @Test
    void anonymousCaller_isRejectedWith401() {
        mockMvc.get().uri(VARIANTS + "/9")
                .assertThat()
                .hasStatus(401);
        verifyNoInteractions(adminVariantService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getVariant_returnsIt() {
        given(adminVariantService.getVariant(4L, 9L)).willReturn(variant(9, 7, true));

        mockMvc.get().uri(VARIANTS + "/9").session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"id": 9, "sku": "LAN-GRN", "attributes": {"color": "green"}, "price": 25.50,
                         "stockQuantity": 7, "active": true}
                        """);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getVariant_ofAnotherProduct_returns404() {
        given(adminVariantService.getVariant(4L, 9L)).willThrow(new NotFoundException("Variant not found: 9"));

        mockMvc.get().uri(VARIANTS + "/9").session(adminSession())
                .assertThat()
                .hasStatus(404)
                .bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createVariant_returns201WithLocation_andPassesTheNormalizedRequest() {
        given(adminVariantService.createVariant(eq(4L), any())).willReturn(variant(9, 7, true));
        Map<String, Object> body = validBody();
        body.put("sku", " lan-grn ");
        body.put("attributes", Map.of("color", " green "));

        var result = mockMvc.post().uri(VARIANTS).with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(body))
                .exchange();

        result.assertThat().hasStatus(201);
        result.assertThat().headers().hasValue(HttpHeaders.LOCATION, VARIANTS + "/9");
        verify(adminVariantService).createVariant(4L, new CreateVariantRequest("LAN-GRN", Map.of("color", "green"),
                new BigDecimal("25.50"), 7));
    }

    // Each body breaks exactly one rule; the error must name that field.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createVariant_invalidFields_returnTheFieldError_withoutCallingTheService() {
        Map<Map<String, Object>, String> invalidBodies = Map.of(
                with("sku", null), "sku",
                with("sku", "LAN GRN"), "sku",
                with("sku", "A".repeat(65)), "sku",
                with("price", null), "price",
                with("price", new BigDecimal("0")), "price",
                with("price", new BigDecimal("-1.00")), "price",
                with("price", new BigDecimal("1.005")), "price",
                with("price", new BigDecimal("100000000.00")), "price",
                with("stockQuantity", null), "stockQuantity",
                with("stockQuantity", -1), "stockQuantity");

        invalidBodies.forEach((invalid, field) ->
                mockMvc.post().uri(VARIANTS).with(csrf().asHeader()).session(adminSession())
                        .contentType(MediaType.APPLICATION_JSON).content(json(invalid))
                        .assertThat()
                        .hasStatus(400)
                        .bodyJson().extractingPath("$.fieldErrors[*].field").asArray().containsExactly(field));
        verifyNoInteractions(adminVariantService);
    }

    // The entry rules are shared with product specifications (KeyValueEntries); each case breaks one of them.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createVariant_invalidAttributes_areRejected() {
        Map<String, String> tooMany = new LinkedHashMap<>();
        for (int i = 1; i <= 21; i++) {
            tooMany.put("key" + i, "value");
        }
        for (Object attributes : List.of(
                Map.of(" ", "green"),
                Map.of(" color", "green"),
                Map.of("color", " "),
                Collections.singletonMap("color", null),
                Map.of("k".repeat(101), "green"),
                Map.of("color", "x".repeat(501)),
                Map.of("color", Map.of("nested", "object")),
                tooMany)) {
            mockMvc.post().uri(VARIANTS).with(csrf().asHeader()).session(adminSession())
                    .contentType(MediaType.APPLICATION_JSON).content(json(with("attributes", attributes)))
                    .assertThat()
                    .hasStatus(400);
        }
        verifyNoInteractions(adminVariantService);
    }

    // Values are text; a number is accepted as its text, as JSON clients commonly send them.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createVariant_numericAttributeValue_isTakenAsText() {
        given(adminVariantService.createVariant(eq(4L), any())).willReturn(variant(9, 7, true));

        mockMvc.post().uri(VARIANTS).with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(with("attributes", Map.of("capacity", 40))))
                .assertThat()
                .hasStatus(201);
        verify(adminVariantService).createVariant(4L, new CreateVariantRequest("LAN-GRN", Map.of("capacity", "40"),
                new BigDecimal("25.50"), 7));
    }

    // The largest price NUMERIC(10, 2) holds, the smallest above zero, and no stock at all are accepted.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createVariant_atTheLimits_isAccepted() {
        given(adminVariantService.createVariant(eq(4L), any())).willReturn(variant(9, 0, true));

        for (String price : new String[] {"99999999.99", "0.01"}) {
            Map<String, Object> body = validBody();
            body.put("sku", "A".repeat(64));
            body.put("price", new BigDecimal(price));
            body.put("stockQuantity", 0);
            body.remove("attributes");
            mockMvc.post().uri(VARIANTS).with(csrf().asHeader()).session(adminSession())
                    .contentType(MediaType.APPLICATION_JSON).content(json(body))
                    .assertThat()
                    .hasStatus(201);
        }
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createVariant_conflicts_return409_andAttributesTooLongTogether_returns400() {
        given(adminVariantService.createVariant(eq(4L), any()))
                .willThrow(new ConflictException("Another variant already uses the SKU LAN-GRN."))
                .willThrow(new FieldValidationException("attributes", "Attributes are too long together."));

        mockMvc.post().uri(VARIANTS).with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(validBody()))
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
        mockMvc.post().uri(VARIANTS).with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(validBody()))
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.fieldErrors[0].field").isEqualTo("attributes");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createVariant_withoutCsrfToken_isRejected() {
        mockMvc.post().uri(VARIANTS).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(validBody()))
                .assertThat()
                .hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        verifyNoInteractions(adminVariantService);
    }

    // The PUT body has no stock: a stale form must not write back an old stock value.
    @Test
    @WithMockUser(roles = "ADMIN")
    void updateVariant_passesSkuAttributesAndPrice_only() {
        given(adminVariantService.updateVariant(eq(4L), eq(9L), any())).willReturn(variant(9, 7, true));

        mockMvc.put().uri(VARIANTS + "/9").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(validBody()))
                .assertThat()
                .hasStatusOk();
        verify(adminVariantService).updateVariant(4L, 9L,
                new VariantRequest("LAN-GRN", Map.of("color", "green"), new BigDecimal("25.50")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateVariant_invalidPrice_isRejectedBeforeTheService() {
        mockMvc.put().uri(VARIANTS + "/9").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(json(with("price", BigDecimal.ZERO)))
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.fieldErrors[*].field").asArray().containsExactly("price");
        verifyNoInteractions(adminVariantService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void setStock_passesTheExpectedAndTheNewValue() {
        given(adminVariantService.setStock(4L, 9L, 7, 0)).willReturn(variant(9, 0, true));

        mockMvc.put().uri(VARIANTS + "/9/stock").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedStockQuantity\": 7, \"stockQuantity\": 0}")
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.stockQuantity").isEqualTo(0);
        verify(adminVariantService).setStock(4L, 9L, 7, 0);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void setStock_negativeOrMissingValues_return400() {
        Map<String, String> invalidBodies = Map.of(
                "{\"expectedStockQuantity\": 7, \"stockQuantity\": -1}", "stockQuantity",
                "{\"expectedStockQuantity\": 7}", "stockQuantity",
                "{\"expectedStockQuantity\": -1, \"stockQuantity\": 3}", "expectedStockQuantity",
                "{\"stockQuantity\": 3}", "expectedStockQuantity");

        invalidBodies.forEach((body, field) ->
                mockMvc.put().uri(VARIANTS + "/9/stock").with(csrf().asHeader()).session(adminSession())
                        .contentType(MediaType.APPLICATION_JSON).content(body)
                        .assertThat()
                        .hasStatus(400)
                        .bodyJson().extractingPath("$.fieldErrors[*].field").asArray().containsExactly(field));
        verifyNoInteractions(adminVariantService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void setStock_whenTheStockChangedSinceItWasRead_returns409() {
        given(adminVariantService.setStock(4L, 9L, 7, 10)).willThrow(new ConflictException(
                "The stock changed to 5 since it was read as 7; check the count again."));

        mockMvc.put().uri(VARIANTS + "/9/stock").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedStockQuantity\": 7, \"stockQuantity\": 10}")
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.message").asString().contains("changed to 5");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @WithMockUser(roles = "ADMIN")
    void updateVariantStatus_passesTheFlag_andReturnsTheVariant(boolean active) {
        given(adminVariantService.setActive(4L, 9L, active)).willReturn(variant(9, 7, active));

        mockMvc.patch().uri(VARIANTS + "/9").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\": %s}".formatted(active))
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.active").isEqualTo(active);
        verify(adminVariantService).setActive(4L, 9L, active);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateVariantStatus_withoutActive_returns400() {
        mockMvc.patch().uri(VARIANTS + "/9").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{}")
                .assertThat()
                .hasStatus(400);
        verifyNoInteractions(adminVariantService);
    }
}
