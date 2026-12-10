package com.store.traveltools.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.order.dto.AdminOrderResponse;
import com.store.traveltools.order.dto.AdminOrderSearchRequest;
import com.store.traveltools.order.dto.AdminOrderSummaryResponse;

// Against the real database: cancelling returns stock to real variant rows, and the list is a query. Each test's
// transaction is rolled back, so it can start from an empty orders table - other test classes commit orders - and
// see exactly its own fixtures. stored() writes pending changes and reads the order back from the database.
// Rollback across separately committed transactions is AdminOrderConcurrencyTest's subject.
@SpringBootTest
@Transactional
class AdminOrderServiceTest extends AbstractIntegrationTest {

    @Autowired
    private AdminOrderService adminOrderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    private record Line(Long productId, Long variantId, int quantity) {
    }

    @BeforeEach
    void startWithoutOrders() {
        jdbcTemplate.update("DELETE FROM order_items");
        jdbcTemplate.update("DELETE FROM orders");
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    // A variant (with its product and category) that order lines can refer to.
    private Line line(int stock, int quantity) {
        String slug = unique("test-order-admin");
        Long categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, slug, description) VALUES (?, ?, 'Fixture.') RETURNING id",
                Long.class, slug, slug);
        Long productId = jdbcTemplate.queryForObject("""
                INSERT INTO products (category_id, name, slug, short_description, description)
                VALUES (?, 'Lantern', ?, 'Short.', 'Full.') RETURNING id
                """, Long.class, categoryId, slug);
        Long variantId = jdbcTemplate.queryForObject("""
                INSERT INTO product_variants (product_id, sku, price, stock_quantity) VALUES (?, ?, 10.00, ?)
                RETURNING id
                """, Long.class, productId, slug.toUpperCase(), stock);
        return new Line(productId, variantId, quantity);
    }

    // An order as checkout leaves it (PENDING), then moved along the allowed path to the wanted status.
    private Order createOrder(OrderStatus status, Line... lines) {
        Order order = new Order("علی", "رضایی", "09121234567", new DeliveryAddress("خیابان آزادی", "تهران",
                "1234567890"), null);
        for (Line line : lines) {
            order.addItem(new OrderItem(line.productId(), line.variantId(), "Lantern", "رنگ: سبز", null,
                    "SKU-" + line.variantId(), line.quantity(), new BigDecimal("10.00")));
        }
        List<OrderStatus> path = switch (status) {
            case PENDING -> List.of();
            case CONFIRMED -> List.of(OrderStatus.CONFIRMED);
            case SHIPPED -> List.of(OrderStatus.CONFIRMED, OrderStatus.SHIPPED);
            case DELIVERED -> List.of(OrderStatus.CONFIRMED, OrderStatus.SHIPPED, OrderStatus.DELIVERED);
            case CANCELLED -> List.of(OrderStatus.CANCELLED);
        };
        path.forEach(order::changeStatus);
        Order saved = orderRepository.save(order);
        entityManager.flush();
        return saved;
    }

    private int stockOf(Line line) {
        return jdbcTemplate.queryForObject("SELECT stock_quantity FROM product_variants WHERE id = ?",
                Integer.class, line.variantId());
    }

    private Order stored(Order order) {
        entityManager.flush();
        entityManager.clear();
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    private void setCreatedAt(Order order, Instant createdAt) {
        jdbcTemplate.update("UPDATE orders SET created_at = ? WHERE id = ?", Timestamp.from(createdAt),
                order.getId());
    }

    private List<Long> ids(AdminOrderSearchRequest request) {
        return adminOrderService.listOrders(request).items().stream().map(AdminOrderSummaryResponse::id).toList();
    }

    @Test
    void getOrder_returnsContactDetailsAndItemsWithTheirCatalogIds() {
        Line lantern = line(5, 2);
        Order order = createOrder(OrderStatus.PENDING, lantern);

        AdminOrderResponse response = adminOrderService.getOrder(order.getId());

        assertThat(response.orderNumber()).startsWith("TT-");
        assertThat(response.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(response.phoneNumber()).isEqualTo("09121234567");
        assertThat(response.city()).isEqualTo("تهران");
        assertThat(response.totalPrice()).isEqualByComparingTo("20.00");
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.productId()).isEqualTo(lantern.productId());
            assertThat(item.productVariantId()).isEqualTo(lantern.variantId());
            assertThat(item.quantity()).isEqualTo(2);
            assertThat(item.totalPrice()).isEqualByComparingTo("20.00");
        });
    }

    // Each step changes the status and updatedAt only: the items, totals, customer details, createdAt and stock stay
    // as they were, and the response shows what was stored.
    @Test
    void anOrderMovesAlongItsLifeCycle_changingOnlyItsStatusAndUpdatedAt() {
        Line lantern = line(5, 2);
        Order order = createOrder(OrderStatus.PENDING, lantern);
        AdminOrderResponse before = adminOrderService.getOrder(order.getId());

        AdminOrderResponse previous = before;
        for (OrderStatus next : List.of(OrderStatus.CONFIRMED, OrderStatus.SHIPPED, OrderStatus.DELIVERED)) {
            AdminOrderResponse response = adminOrderService.changeStatus(order.getId(), next);
            Order stored = stored(order);

            assertThat(response.status()).isEqualTo(next);
            assertThat(stored.getStatus()).isEqualTo(next);
            assertThat(response.updatedAt()).isEqualTo(stored.getUpdatedAt()).isAfter(previous.updatedAt());
            assertThat(stored.getCreatedAt()).isEqualTo(before.createdAt());
            previous = response;
        }

        AdminOrderResponse after = adminOrderService.getOrder(order.getId());
        assertThat(after.items()).isEqualTo(before.items());
        assertThat(after.totalPrice()).isEqualByComparingTo(before.totalPrice());
        assertThat(List.of(after.firstName(), after.lastName(), after.phoneNumber(), after.address(), after.city(),
                after.postalCode())).isEqualTo(List.of(before.firstName(), before.lastName(), before.phoneNumber(),
                before.address(), before.city(), before.postalCode()));
        assertThat(stockOf(lantern)).isEqualTo(5);
    }

    // Checkout took the units when the order was placed; cancelling gives every line's quantity back - also to a
    // variant deactivated since.
    @Test
    void cancelling_returnsEveryLinesUnitsToStock_alsoForAnInactiveVariant() {
        Line lantern = line(5, 2);
        Line tent = line(0, 3);
        jdbcTemplate.update("UPDATE product_variants SET active = FALSE WHERE id = ?", tent.variantId());
        Order order = createOrder(OrderStatus.CONFIRMED, lantern, tent);

        assertThat(adminOrderService.changeStatus(order.getId(), OrderStatus.CANCELLED).status())
                .isEqualTo(OrderStatus.CANCELLED);

        assertThat(stored(order).getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(stockOf(lantern)).isEqualTo(7);
        assertThat(stockOf(tent)).isEqualTo(3);
    }

    // Representative rejected changes (the full table is OrderStatusTest): out of a final status, skipping a step,
    // cancelling a shipped order, and repeating the current status. None changes the order or the stock.
    @ParameterizedTest
    @CsvSource({"SHIPPED, CANCELLED", "DELIVERED, CANCELLED", "CANCELLED, CONFIRMED", "CANCELLED, CANCELLED",
            "PENDING, SHIPPED", "CONFIRMED, CONFIRMED"})
    void aDisallowedChange_isAConflict_andChangesNothing(OrderStatus from, OrderStatus to) {
        Line lantern = line(5, 2);
        Order order = createOrder(from, lantern);
        Instant updatedAt = stored(order).getUpdatedAt();

        assertThatThrownBy(() -> adminOrderService.changeStatus(order.getId(), to))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("%s can't become %s".formatted(from, to));

        Order stored = stored(order);
        assertThat(stored.getStatus()).isEqualTo(from);
        assertThat(stored.getUpdatedAt()).isEqualTo(updatedAt);
        assertThat(stockOf(lantern)).isEqualTo(5);
    }

    @Test
    void unknownOrder_isNotFound() {
        assertThatThrownBy(() -> adminOrderService.getOrder(Long.MAX_VALUE)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminOrderService.changeStatus(Long.MAX_VALUE, OrderStatus.CONFIRMED))
                .isInstanceOf(NotFoundException.class);
    }

    // Newest first by creation time - not by id - with the id deciding between equal times, so pages never repeat or
    // skip an order. The item count counts lines, not joined rows.
    @Test
    void listOrders_isNewestFirst_withTiesByIdNewestFirst_andPages() {
        Line lantern = line(50, 1);
        Order first = createOrder(OrderStatus.PENDING, lantern);
        Order second = createOrder(OrderStatus.CANCELLED, lantern, line(5, 1));
        Order third = createOrder(OrderStatus.PENDING, lantern);
        Instant now = Instant.parse("2026-12-10T10:00:00Z");
        setCreatedAt(first, now.plusSeconds(60)); // the newest, although the oldest id
        setCreatedAt(second, now);
        setCreatedAt(third, now); // same time as second: the higher id comes first
        entityManager.clear();

        PageResponse<AdminOrderSummaryResponse> firstPage = adminOrderService.listOrders(
                new AdminOrderSearchRequest(null, null, 0, 2));
        PageResponse<AdminOrderSummaryResponse> secondPage = adminOrderService.listOrders(
                new AdminOrderSearchRequest(null, null, 1, 2));
        PageResponse<AdminOrderSummaryResponse> beyond = adminOrderService.listOrders(
                new AdminOrderSearchRequest(null, null, 5, 2));

        assertThat(firstPage.items()).extracting(AdminOrderSummaryResponse::id)
                .containsExactly(first.getId(), third.getId());
        assertThat(secondPage.items()).extracting(AdminOrderSummaryResponse::id).containsExactly(second.getId());
        assertThat(secondPage.items().get(0).itemCount()).isEqualTo(2);
        assertThat(List.of(firstPage.totalElements(), (long) firstPage.totalPages())).containsExactly(3L, 2L);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.totalElements()).isEqualTo(3);
    }

    // orderNumber is an exact match (case-insensitive, trimmed, blank means none) and combines with status.
    @Test
    void listOrders_filtersByStatusAndExactOrderNumber() {
        Line lantern = line(50, 1);
        Order pending = createOrder(OrderStatus.PENDING, lantern);
        Order cancelled = createOrder(OrderStatus.CANCELLED, lantern);
        String number = stored(pending).getOrderNumber();

        assertThat(ids(new AdminOrderSearchRequest(OrderStatus.CANCELLED, null, 0, 20)))
                .containsExactly(cancelled.getId());
        assertThat(ids(new AdminOrderSearchRequest(null, " " + number.toLowerCase(), 0, 20)))
                .containsExactly(pending.getId());
        assertThat(ids(new AdminOrderSearchRequest(OrderStatus.PENDING, number, 0, 20)))
                .containsExactly(pending.getId());
        assertThat(ids(new AdminOrderSearchRequest(OrderStatus.CANCELLED, number, 0, 20))).isEmpty();
        assertThat(ids(new AdminOrderSearchRequest(null, number.substring(0, number.length() - 1), 0, 20))).isEmpty();
        assertThat(ids(new AdminOrderSearchRequest(null, "TT-0", 0, 20))).isEmpty();
        assertThat(ids(new AdminOrderSearchRequest(null, "  ", 0, 20)))
                .containsExactlyInAnyOrder(pending.getId(), cancelled.getId());
    }
}
