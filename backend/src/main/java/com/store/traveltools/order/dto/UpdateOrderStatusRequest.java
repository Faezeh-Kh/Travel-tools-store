package com.store.traveltools.order.dto;

import jakarta.validation.constraints.NotNull;

import com.store.traveltools.order.OrderStatus;

public record UpdateOrderStatusRequest(@NotNull OrderStatus status) {
}
