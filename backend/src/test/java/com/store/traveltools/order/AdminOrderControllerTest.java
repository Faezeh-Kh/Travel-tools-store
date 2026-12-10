package com.store.traveltools.order;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.store.traveltools.admin.AdminUserDetailsService;
import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.order.dto.AdminOrderItemResponse;
import com.store.traveltools.order.dto.AdminOrderResponse;
import com.store.traveltools.order.dto.AdminOrderSearchRequest;
import com.store.traveltools.order.dto.AdminOrderSummaryResponse;
import com.store.traveltools.security.AdminSessionVersionFilter;
import com.store.traveltools.security.SecurityConfig;

// The HTTP contract of the admin order endpoints. @WithMockUser plus adminSession() stand in for a logged-in admin
// whose session is still current, and csrf() for a valid CSRF token; the real login flow is covered by
// AdminAuthenticationIntegrationTest.
@Import(SecurityConfig.class)
@WebMvcTest(AdminOrderController.class)
class AdminOrderControllerTest {

    private static final Instant PLACED = Instant.parse("2026-12-10T10:00:00Z");

    @Autowired
    private MockMvcTester mockMvc;

    @MockitoBean
    private AdminOrderService adminOrderService;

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

    private static AdminOrderResponse order(long id, OrderStatus status) {
        return new AdminOrderResponse(id, "TT-100007", status, "علی", "رضایی", "09121234567", "خیابان آزادی",
                "تهران", "1234567890", null,
                List.of(new AdminOrderItemResponse(3L, 9L, "Lantern", "رنگ: سبز", null, "LAN-GRN", 2,
                        new BigDecimal("10.00"), new BigDecimal("20.00"))),
                new BigDecimal("20.00"), PLACED, PLACED);
    }

    // Orders hold customers' names, phone numbers and addresses: none of the endpoints answers without a login.
    @Test
    void anonymousCallers_getNoOrderData() {
        mockMvc.get().uri("/api/admin/orders").assertThat().hasStatus(401);
        mockMvc.get().uri("/api/admin/orders/7").assertThat().hasStatus(401);
        mockMvc.patch().uri("/api/admin/orders/7").with(csrf().asHeader())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"CANCELLED\"}")
                .assertThat().hasStatus(401);
        verifyNoInteractions(adminOrderService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void listOrders_passesTheNormalizedFilters_andReturnsAPage() {
        given(adminOrderService.listOrders(any())).willReturn(new PageResponse<>(List.of(
                new AdminOrderSummaryResponse(7L, "TT-100007", OrderStatus.PENDING, "علی", "رضایی", "تهران",
                        new BigDecimal("20.00"), 1, PLACED)), 0, 20, 1, 1));

        mockMvc.get().uri("/api/admin/orders").param("status", "PENDING").param("orderNumber", " tt-100007")
                .session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"items": [{"id": 7, "orderNumber": "TT-100007", "status": "PENDING", "itemCount": 1}],
                         "totalElements": 1}
                        """);
        verify(adminOrderService).listOrders(new AdminOrderSearchRequest(OrderStatus.PENDING, "TT-100007", 0, 20));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void listOrders_unknownStatusOrOversizedPage_returns400() {
        for (String query : List.of("status=LOST", "size=101", "size=0", "page=-1", "page=abc", "size=ten")) {
            mockMvc.get().uri("/api/admin/orders?" + query).session(adminSession())
                    .assertThat()
                    .hasStatus(400);
        }
        verifyNoInteractions(adminOrderService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getOrder_returnsItWithItsItems() {
        given(adminOrderService.getOrder(7L)).willReturn(order(7, OrderStatus.PENDING));

        mockMvc.get().uri("/api/admin/orders/7").session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        {"id": 7, "orderNumber": "TT-100007", "status": "PENDING", "phoneNumber": "09121234567",
                         "items": [{"productId": 3, "productVariantId": 9, "sku": "LAN-GRN", "quantity": 2}]}
                        """);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getOrder_unknownId_returns404() {
        given(adminOrderService.getOrder(99L)).willThrow(new NotFoundException("Order not found: 99"));

        mockMvc.get().uri("/api/admin/orders/99").session(adminSession())
                .assertThat()
                .hasStatus(404)
                .bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED"})
    @WithMockUser(roles = "ADMIN")
    void updateOrderStatus_passesTheRequestedStatus_andReturnsTheOrder(OrderStatus status) {
        given(adminOrderService.changeStatus(7L, status)).willReturn(order(7, status));

        mockMvc.patch().uri("/api/admin/orders/7").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"%s\"}".formatted(status))
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo(status.name());
        verify(adminOrderService).changeStatus(7L, status);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateOrderStatus_unknownOrder_returns404() {
        given(adminOrderService.changeStatus(99L, OrderStatus.CONFIRMED))
                .willThrow(new NotFoundException("Order not found: 99"));

        mockMvc.patch().uri("/api/admin/orders/99").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"CONFIRMED\"}")
                .assertThat()
                .hasStatus(404);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateOrderStatus_disallowedTransition_returns409() {
        given(adminOrderService.changeStatus(7L, OrderStatus.CANCELLED))
                .willThrow(new ConflictException("An order that is SHIPPED can't become CANCELLED."));

        mockMvc.patch().uri("/api/admin/orders/7").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"CANCELLED\"}")
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.message").isEqualTo("An order that is SHIPPED can't become CANCELLED.");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateOrderStatus_missingOrUnknownStatus_returns400() {
        // A number must not be taken as an enum position: {"status": 1} is not a way to say CONFIRMED.
        for (String body : List.of("{}", "{\"status\": null}", "{\"status\": \"LOST\"}", "{\"status\": 1}",
                "{\"status\": \"cancelled\"}")) {
            mockMvc.patch().uri("/api/admin/orders/7").with(csrf().asHeader()).session(adminSession())
                    .contentType(MediaType.APPLICATION_JSON).content(body)
                    .assertThat()
                    .hasStatus(400);
        }
        verifyNoInteractions(adminOrderService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateOrderStatus_withoutCsrfToken_isRejected() {
        mockMvc.patch().uri("/api/admin/orders/7").session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"CANCELLED\"}")
                .assertThat()
                .hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        verifyNoInteractions(adminOrderService);
    }
}
