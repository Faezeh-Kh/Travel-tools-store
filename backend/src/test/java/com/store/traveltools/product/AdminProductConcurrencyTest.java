package com.store.traveltools.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.HeldTransaction;
import com.store.traveltools.cart.CartService;
import com.store.traveltools.cart.dto.AddCartItemRequest;
import com.store.traveltools.order.OrderService;
import com.store.traveltools.order.dto.PlaceOrderRequest;
import com.store.traveltools.category.AdminCategoryService;
import com.store.traveltools.category.Category;
import com.store.traveltools.category.CategoryRepository;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.product.dto.ProductRequest;

// Product changes racing category changes, checkouts and each other. No test transaction: each request runs in
// its own, independently committing transaction. The first request's transaction is held open (HeldTransaction)
// until the database reports the second one waiting for it, and only then commits. Each test creates its own rows.
@SpringBootTest
class AdminProductConcurrencyTest extends AbstractIntegrationTest {

    private static final PlaceOrderRequest ORDER = new PlaceOrderRequest("علی", "رضایی", "09121234567",
            "خیابان آزادی، پلاک ۱۰", "تهران", "1234567890", null);

    @Autowired
    private AdminProductService adminProductService;

    @Autowired
    private AdminCategoryService adminCategoryService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private ProductVariantRepository productVariantRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private CartService cartService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Category createCategory() {
        String slug = unique("test-category");
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO categories (name, slug, description, active) VALUES (?, ?, 'Fixture.', TRUE) RETURNING id
                """, Long.class, "Name " + slug, slug);
        return categoryRepository.findById(id).orElseThrow();
    }

    private Product createProduct(Category category, boolean active) {
        return productRepository.save(new Product(category, unique("Product"), unique("test-product"), "Short.",
                "Full.", List.of(), Map.of(), active));
    }

    private ProductVariant createVariant(Product product, int stock) {
        return productVariantRepository.save(
                new ProductVariant(product, unique("SKU"), Map.of(), new BigDecimal("10.00"), stock, true));
    }

    private int stockOf(ProductVariant variant) {
        return jdbcTemplate.queryForObject("SELECT stock_quantity FROM product_variants WHERE id = ?",
                Integer.class, variant.getId());
    }

    private int orderItemCount(ProductVariant variant) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM order_items WHERE product_variant_id = ?",
                Integer.class, variant.getId());
    }

    private <T> HeldTransaction<T> holdOpen(Supplier<T> firstRequest) throws InterruptedException {
        return HeldTransaction.start(transactionManager, jdbcTemplate, firstRequest);
    }

    private Product stored(Product product) {
        return productRepository.findById(product.getId()).orElseThrow();
    }

    private boolean categoryActive(Category category) {
        return categoryRepository.findById(category.getId()).orElseThrow().isActive();
    }

    private static Throwable failureOf(Future<?> request) throws InterruptedException, TimeoutException {
        try {
            request.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return e.getCause();
        }
        throw new AssertionError("Expected the request to fail, but it succeeded.");
    }

    // A product is being activated while its category is deactivated. Each check alone passes (the category is
    // active; the category has no active product), but both together would leave an active product in a hidden
    // category. The activation holds the category lock, so the deactivation waits and then sees the active product.
    @Test
    void categoryDeactivation_duringAProductActivation_isRejected() throws Exception {
        Category category = createCategory();
        Product product = createProduct(category, false);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> activation = holdOpen(() -> adminProductService.setActive(product.getId(), true))) {
            Future<?> deactivation = executor.submit(() -> adminCategoryService.setActive(category.getId(), false));
            activation.awaitAnotherTransactionBlocked();

            activation.commit();
            assertThat(failureOf(deactivation)).isInstanceOf(ConflictException.class);
        }

        assertThat(stored(product).isActive()).isTrue();
        assertThat(categoryActive(category)).isTrue();
    }

    // The other order: the category deactivation holds the lock; the activation waits, then finds it inactive.
    @Test
    void productActivation_duringACategoryDeactivation_isRejected() throws Exception {
        Category category = createCategory();
        Product product = createProduct(category, false);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivation = holdOpen(
                        () -> adminCategoryService.setActive(category.getId(), false))) {
            Future<?> activation = executor.submit(() -> adminProductService.setActive(product.getId(), true));
            deactivation.awaitAnotherTransactionBlocked();

            deactivation.commit();
            assertThat(failureOf(activation)).isInstanceOf(ConflictException.class);
        }

        assertThat(stored(product).isActive()).isFalse();
        assertThat(categoryActive(category)).isFalse();
    }

    // Moving an active product into a category that is being deactivated: the move waits for the deactivation,
    // then finds the category inactive.
    @Test
    void movingAnActiveProduct_intoACategoryBeingDeactivated_isRejected() throws Exception {
        Category from = createCategory();
        Category to = createCategory();
        Product product = createProduct(from, true);
        ProductRequest move = new ProductRequest(to.getId(), product.getName(), product.getSlug(), "Short.",
                "Full.", Map.of());

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivation = holdOpen(() -> adminCategoryService.setActive(to.getId(), false))) {
            Future<?> moving = executor.submit(() -> adminProductService.updateProduct(product.getId(), move));
            deactivation.awaitAnotherTransactionBlocked();

            deactivation.commit();
            assertThat(failureOf(moving)).isInstanceOf(ConflictException.class);
        }

        assertThat(stored(product).getCategory().getId()).isEqualTo(from.getId());
    }

    // A checkout (the real OrderService) is running when the product is deactivated. The deactivation waits for the
    // checkout's variant lock, so the checkout completes against the product it checked: the order is placed, the
    // stock reduced, and the product is inactive afterwards.
    @Test
    void productDeactivation_duringACheckout_waitsForIt() throws Exception {
        Product product = createProduct(createCategory(), true);
        ProductVariant variant = createVariant(product, 5);
        UUID cartId = cartService.addItem(null, new AddCartItemRequest(variant.getId(), 2)).id();

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> checkout = holdOpen(() -> orderService.placeOrder(cartId, ORDER))) {
            Future<?> deactivation = executor.submit(() -> adminProductService.setActive(product.getId(), false));
            checkout.awaitAnotherTransactionBlocked();

            checkout.commit();
            deactivation.get(10, TimeUnit.SECONDS);
        }

        assertThat(orderItemCount(variant)).isEqualTo(1);
        assertThat(stockOf(variant)).isEqualTo(3);
        assertThat(stored(product).isActive()).isFalse();
    }

    // The other order: the deactivation is running when a checkout starts. The checkout waits for the variant lock,
    // then reads the product - after the lock - as inactive and is rejected: no order, stock unchanged.
    @Test
    void checkout_duringAProductDeactivation_isRejected() throws Exception {
        Product product = createProduct(createCategory(), true);
        ProductVariant variant = createVariant(product, 5);
        UUID cartId = cartService.addItem(null, new AddCartItemRequest(variant.getId(), 2)).id();

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivation = holdOpen(
                        () -> adminProductService.setActive(product.getId(), false))) {
            Future<?> checkout = executor.submit(() -> orderService.placeOrder(cartId, ORDER));
            deactivation.awaitAnotherTransactionBlocked();

            deactivation.commit();
            assertThat(failureOf(checkout)).isInstanceOf(ConflictException.class);
        }

        assertThat(orderItemCount(variant)).isZero();
        assertThat(stockOf(variant)).isEqualTo(5);
    }

    // Activation reads the product's category id, then locks that category and the product. Here a move to
    // another category commits in between: the activation has locked the old category, which no longer protects
    // anything, so it must give up rather than activate the product unchecked in its new category.
    @Test
    void productActivation_whileTheProductIsMoved_isRejected() throws Exception {
        Category from = createCategory();
        Category to = createCategory();
        Product product = createProduct(from, false);
        ProductRequest move = new ProductRequest(to.getId(), product.getName(), product.getSlug(), "Short.",
                "Full.", Map.of());

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> moving = holdOpen(() -> adminProductService.updateProduct(product.getId(), move))) {
            Future<?> activation = executor.submit(() -> adminProductService.setActive(product.getId(), true));
            moving.awaitAnotherTransactionBlocked();

            moving.commit();
            assertThat(failureOf(activation)).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("moved");
        }

        Product stored = stored(product);
        assertThat(stored.getCategory().getId()).isEqualTo(to.getId());
        assertThat(stored.isActive()).isFalse();
    }

    // The move commits first: the category's deactivation waits for the move's lock on it, then finds the active
    // product that just arrived.
    @Test
    void categoryDeactivation_duringAMoveOfAnActiveProductIntoIt_isRejected() throws Exception {
        Category from = createCategory();
        Category to = createCategory();
        Product product = createProduct(from, true);
        ProductRequest move = new ProductRequest(to.getId(), product.getName(), product.getSlug(), "Short.",
                "Full.", Map.of());

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> moving = holdOpen(() -> adminProductService.updateProduct(product.getId(), move))) {
            Future<?> deactivation = executor.submit(() -> adminCategoryService.setActive(to.getId(), false));
            moving.awaitAnotherTransactionBlocked();

            moving.commit();
            assertThat(failureOf(deactivation)).isInstanceOf(ConflictException.class);
        }

        assertThat(stored(product).getCategory().getId()).isEqualTo(to.getId());
        assertThat(categoryActive(to)).isTrue();
    }

    // Two admins create a product with the same slug. Both pass the "already used?" check, because neither sees
    // the other's uncommitted row, so the unique constraint decides: the second insert waits for the first and then
    // fails with a DataIntegrityViolationException, which the API answers with 409 (see AdminUserControllerTest).
    // Edits that collide end at the same constraint and translation.
    @Test
    void twoProductsCreatedWithTheSameSlugAtOnce_createOne() throws Exception {
        Category category = createCategory();
        String slug = unique("wanted");
        ProductRequest request = new ProductRequest(category.getId(), "Lantern", slug, "Short.", "Full.", Map.of());

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> first = holdOpen(() -> adminProductService.createProduct(request))) {
            Future<?> second = executor.submit(() -> adminProductService.createProduct(request));
            first.awaitAnotherTransactionBlocked();

            first.commit();
            assertThat(failureOf(second)).isInstanceOf(DataIntegrityViolationException.class);
        }

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM products WHERE slug = ?", Integer.class, slug))
                .isEqualTo(1);
    }

    // An edit arrives while a deactivation is in progress. Hibernate writes every column, so an edit that read the
    // product before the deactivation committed would write active = true back. It waits for the product lock
    // instead, and both changes survive.
    @Test
    void anEditDuringADeactivation_keepsTheProductInactive() throws Exception {
        Category category = createCategory();
        Product product = createProduct(category, true);
        ProductRequest edit = new ProductRequest(category.getId(), "Edited", product.getSlug(), "Short.", "Full.",
                Map.of());

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivation = holdOpen(
                        () -> adminProductService.setActive(product.getId(), false))) {
            Future<?> editing = executor.submit(() -> adminProductService.updateProduct(product.getId(), edit));
            deactivation.awaitAnotherTransactionBlocked();

            deactivation.commit();
            editing.get(10, TimeUnit.SECONDS);
        }

        Product stored = stored(product);
        assertThat(stored.getName()).isEqualTo("Edited");
        assertThat(stored.isActive()).isFalse();
    }
}
