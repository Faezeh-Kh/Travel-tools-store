package com.store.traveltools.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.HeldTransaction;
import com.store.traveltools.cart.CartService;
import com.store.traveltools.cart.dto.AddCartItemRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.order.dto.PlaceOrderRequest;
import com.store.traveltools.product.AdminVariantService;

// Order status changes - cancels above all - racing checkouts, admins, and each other, plus a cancel failing part
// way. No test transaction: each request runs in its own, independently committing transaction, as in production.
// In the races, the first request's transaction is held open (HeldTransaction) until the database reports the second
// one waiting for it, and only then commits. Orders are placed through the real checkout, on variants each test
// creates.
@SpringBootTest
class AdminOrderConcurrencyTest extends AbstractIntegrationTest {

    private static final PlaceOrderRequest ORDER = new PlaceOrderRequest("علی", "رضایی", "09121234567",
            "خیابان آزادی، پلاک ۱۰", "تهران", "1234567890", null);

    @Autowired
    private AdminOrderService adminOrderService;

    @Autowired
    private AdminVariantService adminVariantService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private CartService cartService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private record Variant(Long productId, Long id) {
    }

    private Variant createVariant(int stock) {
        String slug = "test-order-cancel-" + UUID.randomUUID().toString().substring(0, 8);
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
        return new Variant(productId, variantId);
    }

    // A cart with the given variants, added in the given order (one unit each unless quantity is given).
    private UUID cart(int quantity, Variant... variants) {
        UUID cartId = null;
        for (Variant variant : variants) {
            cartId = cartService.addItem(cartId, new AddCartItemRequest(variant.id(), quantity)).id();
        }
        return cartId;
    }

    private Long placeOrder(UUID cartId) {
        String number = orderService.placeOrder(cartId, ORDER).orderNumber();
        return orderRepository.findByOrderNumber(number).orElseThrow().getId();
    }

    private int stockOf(Variant variant) {
        return jdbcTemplate.queryForObject("SELECT stock_quantity FROM product_variants WHERE id = ?",
                Integer.class, variant.id());
    }

    private OrderStatus statusOf(Long orderId) {
        return OrderStatus.valueOf(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?",
                String.class, orderId));
    }

    private int orderLinesFor(Variant variant) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM order_items WHERE product_variant_id = ?",
                Integer.class, variant.id());
    }

    private <T> HeldTransaction<T> holdOpen(Supplier<T> firstRequest) throws InterruptedException {
        return HeldTransaction.start(transactionManager, jdbcTemplate, firstRequest);
    }

    private static Throwable failureOf(Future<?> request) throws InterruptedException, TimeoutException {
        try {
            request.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return e.getCause();
        }
        throw new AssertionError("Expected the request to fail, but it succeeded.");
    }

    // A cancel fails part way: a test-only trigger rejects the stock update of the second variant, after the order's
    // and the first variant's updates have been written (Hibernate writes them in the order it loaded them). The
    // whole transaction rolls back: both stocks and the order status are as before.
    @Test
    void aCancelFailingPartWay_changesNothing() {
        Variant first = createVariant(5);
        Variant second = createVariant(5);
        Long orderId = placeOrder(cart(2, first, second));

        // DDL takes no bind parameters; the id is a number this test's own insert returned.
        jdbcTemplate.execute("""
                CREATE FUNCTION test_fail_variant_update() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.id = %d THEN
                        RAISE EXCEPTION 'simulated failure while returning stock';
                    END IF;
                    RETURN NEW;
                END $$
                """.formatted(second.id()));
        jdbcTemplate.execute("""
                CREATE TRIGGER test_fail_variant_update BEFORE UPDATE ON product_variants
                FOR EACH ROW EXECUTE FUNCTION test_fail_variant_update()
                """);
        try {
            assertThatThrownBy(() -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED))
                    .hasStackTraceContaining("simulated failure while returning stock");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS test_fail_variant_update ON product_variants");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS test_fail_variant_update()");
        }

        assertThat(stockOf(first)).isEqualTo(3);
        assertThat(stockOf(second)).isEqualTo(3);
        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.PENDING);
    }

    // Two admins cancel the same order. The order lock makes the second wait; it then finds the order cancelled and
    // is rejected, so the two units come back once, not twice.
    @Test
    void twoCancelsOfTheSameOrderAtOnce_returnTheUnitsOnce() throws Exception {
        Variant variant = createVariant(5);
        Long orderId = placeOrder(cart(2, variant));

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> first = holdOpen(
                        () -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED))) {
            Future<?> second = executor.submit(() -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED));
            first.awaitAnotherTransactionBlocked();

            first.commit();
            assertThat(failureOf(second)).isInstanceOf(ConflictException.class);
        }

        assertThat(stockOf(variant)).isEqualTo(5);
        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.CANCELLED);
    }

    // Two different orders with the same two variants, their lines in opposite orders, are cancelled at once. Both
    // lock the variants sorted by id, so the second waits for the first instead of deadlocking, and every unit comes
    // back: 5 - 1 - 2 + 1 + 2 = 5.
    @Test
    void cancellingTwoOrdersWithTheSameVariantsAtOnce_returnsAllUnits() throws Exception {
        Variant first = createVariant(5);
        Variant second = createVariant(5);
        Long orderA = placeOrder(cart(1, first, second));
        Long orderB = placeOrder(cart(2, second, first));

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> cancelA = holdOpen(
                        () -> adminOrderService.changeStatus(orderA, OrderStatus.CANCELLED))) {
            Future<?> cancelB = executor.submit(() -> adminOrderService.changeStatus(orderB, OrderStatus.CANCELLED));
            cancelA.awaitAnotherTransactionBlocked();

            cancelA.commit();
            cancelB.get(10, TimeUnit.SECONDS);
        }

        assertThat(stockOf(first)).isEqualTo(5);
        assertThat(stockOf(second)).isEqualTo(5);
        assertThat(statusOf(orderA)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(statusOf(orderB)).isEqualTo(OrderStatus.CANCELLED);
    }

    // One admin ships a confirmed order while another cancels it. Whichever holds the order lock first wins; the
    // other then finds a status it can't change and is rejected. Shipping first: the order stays shipped and its
    // units stay sold.
    @Test
    void aCancel_duringShipping_isRejected_andTheUnitsStaySold() throws Exception {
        Variant variant = createVariant(5);
        Long orderId = placeOrder(cart(2, variant));
        adminOrderService.changeStatus(orderId, OrderStatus.CONFIRMED);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> shipping = holdOpen(
                        () -> adminOrderService.changeStatus(orderId, OrderStatus.SHIPPED))) {
            Future<?> cancel = executor.submit(() -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED));
            shipping.awaitAnotherTransactionBlocked();

            shipping.commit();
            assertThat(failureOf(cancel)).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("SHIPPED can't become CANCELLED");
        }

        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.SHIPPED);
        assertThat(stockOf(variant)).isEqualTo(3);
    }

    // The other order: cancelling first. Shipping then finds the order cancelled and is rejected; the units are back.
    @Test
    void shipping_duringACancel_isRejected_andTheUnitsAreBack() throws Exception {
        Variant variant = createVariant(5);
        Long orderId = placeOrder(cart(2, variant));
        adminOrderService.changeStatus(orderId, OrderStatus.CONFIRMED);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> cancel = holdOpen(
                        () -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED))) {
            Future<?> shipping = executor.submit(() -> adminOrderService.changeStatus(orderId, OrderStatus.SHIPPED));
            cancel.awaitAnotherTransactionBlocked();

            cancel.commit();
            assertThat(failureOf(shipping)).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("CANCELLED can't become SHIPPED");
        }

        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(stockOf(variant)).isEqualTo(5);
    }

    // The last two units were sold, and another customer is checking out the same two. While a cancel returning them
    // is in progress, the checkout waits for the variant lock, then finds them back in stock and places its order.
    @Test
    void aCheckout_duringACancel_seesTheReturnedUnits() throws Exception {
        Variant variant = createVariant(2);
        UUID waitingCart = cart(2, variant); // filled while the units were still in stock
        Long orderId = placeOrder(cart(2, variant));

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> cancel = holdOpen(
                        () -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED))) {
            Future<?> checkout = executor.submit(() -> orderService.placeOrder(waitingCart, ORDER));
            cancel.awaitAnotherTransactionBlocked();

            cancel.commit();
            checkout.get(10, TimeUnit.SECONDS);
        }

        assertThat(stockOf(variant)).isZero();
        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orderLinesFor(variant)).isEqualTo(2);
    }

    // The other order, with two variants whose lines are in opposite orders in the cart and the cancelled order:
    // both sort their variant locks by id, so the cancel waits for the checkout, then adds its units to the stock
    // the checkout left: 5 - 2 (cancelled order) - 1 (checkout) + 2 = 4 for each.
    @Test
    void aCancel_duringACheckoutOfTheSameVariants_waitsForIt_andNoUnitIsLost() throws Exception {
        Variant first = createVariant(5);
        Variant second = createVariant(5);
        UUID otherCart = cart(1, second, first);
        Long orderId = placeOrder(cart(2, first, second));

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> checkout = holdOpen(() -> orderService.placeOrder(otherCart, ORDER))) {
            Future<?> cancel = executor.submit(() -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED));
            checkout.awaitAnotherTransactionBlocked();

            checkout.commit();
            cancel.get(10, TimeUnit.SECONDS);
        }

        assertThat(stockOf(first)).isEqualTo(4);
        assertThat(stockOf(second)).isEqualTo(4);
        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orderLinesFor(first)).isEqualTo(2);
    }

    // An admin counted against the 3 they saw while a cancel returns 2 units: after the cancel the stock is 5, so the
    // count is outdated and rejected rather than overwriting the returned units.
    @Test
    void aStockChange_duringACancel_isRejected_andTheReturnedUnitsStay() throws Exception {
        Variant variant = createVariant(5);
        Long orderId = placeOrder(cart(2, variant));

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> cancel = holdOpen(
                        () -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED))) {
            Future<?> stock = executor.submit(
                    () -> adminVariantService.setStock(variant.productId(), variant.id(), 3, 10));
            cancel.awaitAnotherTransactionBlocked();

            cancel.commit();
            assertThat(failureOf(stock)).isInstanceOf(ConflictException.class).hasMessageContaining("changed to 5");
        }

        assertThat(stockOf(variant)).isEqualTo(5);
        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.CANCELLED);
    }

    // The other order: the admin's count (3 -> 10) commits first. The cancel waits for it, then adds the order's two
    // units to the counted stock - they weren't on the shelf when counted, they come back now.
    @Test
    void aCancel_duringAStockChange_addsItsUnitsToTheCountedStock() throws Exception {
        Variant variant = createVariant(5);
        Long orderId = placeOrder(cart(2, variant));

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> stock = holdOpen(
                        () -> adminVariantService.setStock(variant.productId(), variant.id(), 3, 10))) {
            Future<?> cancel = executor.submit(() -> adminOrderService.changeStatus(orderId, OrderStatus.CANCELLED));
            stock.awaitAnotherTransactionBlocked();

            stock.commit();
            cancel.get(10, TimeUnit.SECONDS);
        }

        assertThat(stockOf(variant)).isEqualTo(12);
        assertThat(statusOf(orderId)).isEqualTo(OrderStatus.CANCELLED);
    }
}
