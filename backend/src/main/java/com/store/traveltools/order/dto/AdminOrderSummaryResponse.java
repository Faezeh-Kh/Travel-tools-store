package com.store.traveltools.order.dto;

import java.math.BigDecimal;
import java.time.Instant;

import com.store.traveltools.order.OrderStatus;

// One row of the admin order list. itemCount is the number of order lines, not of units.
public record AdminOrderSummaryResponse(Long id, String orderNumber, OrderStatus status, String firstName,
        String lastName, String city, BigDecimal totalPrice, int itemCount, Instant createdAt) {
}
