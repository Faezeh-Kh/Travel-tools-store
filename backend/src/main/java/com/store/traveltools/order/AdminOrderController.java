package com.store.traveltools.order;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.store.traveltools.common.OpenApiConfig;
import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.order.dto.AdminOrderResponse;
import com.store.traveltools.order.dto.AdminOrderSearchRequest;
import com.store.traveltools.order.dto.AdminOrderSummaryResponse;
import com.store.traveltools.order.dto.UpdateOrderStatusRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

// Admin-only (SecurityConfig protects /api/admin/**). Customers read their order through OrderController.
@RestController
@RequestMapping("/api/admin/orders")
@SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
public class AdminOrderController {

    private final AdminOrderService adminOrderService;

    public AdminOrderController(AdminOrderService adminOrderService) {
        this.adminOrderService = adminOrderService;
    }

    @Operation(summary = "List orders, newest first",
            description = "Optional filters: status, and orderNumber (exact, case-insensitive).")
    @GetMapping
    public PageResponse<AdminOrderSummaryResponse> listOrders(@Valid @ModelAttribute AdminOrderSearchRequest request) {
        return adminOrderService.listOrders(request);
    }

    @Operation(summary = "Get an order with its contact details and items")
    @GetMapping("/{id}")
    public AdminOrderResponse getOrder(@PathVariable Long id) {
        return adminOrderService.getOrder(id);
    }

    @Operation(summary = "Change an order's status",
            description = "Allowed: PENDING -> CONFIRMED or CANCELLED; CONFIRMED -> SHIPPED or CANCELLED; "
                    + "SHIPPED -> DELIVERED. Anything else, including the current status, is a 409. Cancelling "
                    + "returns the order's units to stock.")
    @PatchMapping("/{id}")
    public AdminOrderResponse updateOrderStatus(@PathVariable Long id,
            @Valid @RequestBody UpdateOrderStatusRequest request) {
        return adminOrderService.changeStatus(id, request.status());
    }
}
