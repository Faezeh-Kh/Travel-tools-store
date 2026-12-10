package com.store.traveltools.order.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.store.traveltools.order.OrderStatus;

// An order as admins see it. Unlike OrderResponse (the customer's), it carries the id admins address it by and
// not the access token, which only the customer's confirmation link needs.
public record AdminOrderResponse(
        Long id,
        String orderNumber,
        OrderStatus status,
        String firstName,
        String lastName,
        String phoneNumber,
        String address,
        String city,
        String postalCode,
        String notes,
        List<AdminOrderItemResponse> items,
        BigDecimal totalPrice,
        Instant createdAt,
        Instant updatedAt) {
}
