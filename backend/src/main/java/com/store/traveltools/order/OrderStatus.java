package com.store.traveltools.order;

// An order's life cycle. Checkout creates orders as PENDING; admins move them on (AdminOrderService):
//
//   PENDING   -> CONFIRMED | CANCELLED
//   CONFIRMED -> SHIPPED   | CANCELLED
//   SHIPPED   -> DELIVERED
//   DELIVERED and CANCELLED are final.
//
// An order can only be cancelled before it ships: taking back shipped goods would be a return, which the store
// doesn't handle yet.
public enum OrderStatus {
    PENDING,
    CONFIRMED,
    SHIPPED,
    DELIVERED,
    CANCELLED;

    // Moving to the current status is not a change either: a repeated "cancel" must not look like a second success.
    public boolean canChangeTo(OrderStatus next) {
        return switch (this) {
            case PENDING -> next == CONFIRMED || next == CANCELLED;
            case CONFIRMED -> next == SHIPPED || next == CANCELLED;
            case SHIPPED -> next == DELIVERED;
            case DELIVERED, CANCELLED -> false;
        };
    }
}
