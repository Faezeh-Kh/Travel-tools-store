package com.store.traveltools.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

// Every pair of statuses, so a transition added or removed by mistake shows up here.
class OrderStatusTest {

    private static final Set<String> ALLOWED = Set.of(
            "PENDING>CONFIRMED", "PENDING>CANCELLED",
            "CONFIRMED>SHIPPED", "CONFIRMED>CANCELLED",
            "SHIPPED>DELIVERED");

    @Test
    void onlyTheDocumentedTransitionsAreAllowed() {
        for (OrderStatus from : OrderStatus.values()) {
            for (OrderStatus to : OrderStatus.values()) {
                assertThat(from.canChangeTo(to)).as("%s -> %s", from, to)
                        .isEqualTo(ALLOWED.contains(from + ">" + to));
            }
        }
    }
}
