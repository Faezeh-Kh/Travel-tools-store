package com.store.traveltools.order.dto;

import java.util.Locale;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import com.store.traveltools.order.OrderStatus;

// Query parameters of the admin order list. Without status or orderNumber, every order matches. orderNumber is
// an exact match, trimmed and uppercased ("tt-100123" finds TT-100123).
public record AdminOrderSearchRequest(
        OrderStatus status,
        @Size(max = 20) String orderNumber,
        @Min(0) Integer page,
        @Min(1) @Max(100) Integer size) {

    // Boxed types so an absent parameter binds to null (see ProductSearchRequest).
    public AdminOrderSearchRequest {
        orderNumber = orderNumber == null || orderNumber.isBlank() ? null : orderNumber.strip().toUpperCase(Locale.ROOT);
        if (page == null) {
            page = 0;
        }
        if (size == null) {
            size = 20;
        }
    }
}
