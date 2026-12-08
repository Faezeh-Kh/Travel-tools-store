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
import com.store.traveltools.category.CategoryRepository;
import com.store.traveltools.common.GlobalExceptionHandler;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.order.OrderService;
import com.store.traveltools.order.dto.PlaceOrderRequest;
import com.store.traveltools.product.dto.CreateVariantRequest;
import com.store.traveltools.product.dto.VariantRequest;

// Admin variant changes racing the real checkout and each other. No test transaction: each request runs in its own,
// independently committing transaction. The first request's transaction is held open (HeldTransaction) until the
// database reports the second one waiting for it, and only then commits. Each test creates its own rows; every
// checkout buys 2 of a variant that starts with 5 in stock at 10.00.
@SpringBootTest
class AdminVariantConcurrencyTest extends AbstractIntegrationTest {

    private static final PlaceOrderRequest ORDER = new PlaceOrderRequest("علی", "رضایی", "09121234567",
            "خیابان آزادی، پلاک ۱۰", "تهران", "1234567890", null);

    @Autowired
    private AdminVariantService adminVariantService;

    @Autowired
    private AdminProductService adminProductService;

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
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private Product createProduct() {
        String slug = unique("test-category").toLowerCase();
        Long categoryId = jdbcTemplate.queryForObject("""
                INSERT INTO categories (name, slug, description, active) VALUES (?, ?, 'Fixture.', TRUE) RETURNING id
                """, Long.class, "Name " + slug, slug);
        return productRepository.save(new Product(categoryRepository.findById(categoryId).orElseThrow(),
                "Lantern", unique("test-product").toLowerCase(), "Short.", "Full.", List.of(), Map.of(), true));
    }

    private ProductVariant createVariant(Product product) {
        return productVariantRepository.save(new ProductVariant(product, unique("SKU"), Map.of("color", "green"),
                new BigDecimal("10.00"), 5, true));
    }

    private UUID cartBuyingTwo(ProductVariant variant) {
        return cartService.addItem(null, new AddCartItemRequest(variant.getId(), 2)).id();
    }

    private ProductVariant stored(ProductVariant variant) {
        return productVariantRepository.findById(variant.getId()).orElseThrow();
    }

    private List<BigDecimal> orderedUnitPrices(ProductVariant variant) {
        return jdbcTemplate.queryForList("SELECT unit_price FROM order_items WHERE product_variant_id = ?",
                BigDecimal.class, variant.getId());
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

    // A price change arrives while a checkout holds the variant. It waits: the order keeps the price it was placed
    // at, and the edit - which writes every column - doesn't write back the stock from before the sale.
    @Test
    void aPriceChange_duringACheckout_waits_andKeepsTheSalesStockReduction() throws Exception {
        ProductVariant variant = createVariant(createProduct());
        Long productId = variant.getProduct().getId();
        UUID cartId = cartBuyingTwo(variant);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> checkout = holdOpen(() -> orderService.placeOrder(cartId, ORDER))) {
            Future<?> edit = executor.submit(() -> adminVariantService.updateVariant(productId, variant.getId(),
                    new VariantRequest(variant.getSku(), Map.of("color", "green"), new BigDecimal("12.00"))));
            checkout.awaitAnotherTransactionBlocked();

            checkout.commit();
            edit.get(10, TimeUnit.SECONDS);
        }

        ProductVariant stored = stored(variant);
        assertThat(stored.getStockQuantity()).isEqualTo(3);
        assertThat(stored.getPrice()).isEqualByComparingTo("12.00");
        assertThat(orderedUnitPrices(variant)).singleElement().satisfies(price ->
                assertThat(price).isEqualByComparingTo("10.00"));
    }

    // The other order: a checkout that starts during the price change waits, then sells at the new price.
    @Test
    void aCheckout_duringAPriceChange_usesTheNewPrice() throws Exception {
        ProductVariant variant = createVariant(createProduct());
        Long productId = variant.getProduct().getId();
        UUID cartId = cartBuyingTwo(variant);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> edit = holdOpen(() -> adminVariantService.updateVariant(productId,
                        variant.getId(), new VariantRequest(variant.getSku(), Map.of("color", "green"),
                                new BigDecimal("12.00"))))) {
            Future<?> checkout = executor.submit(() -> orderService.placeOrder(cartId, ORDER));
            edit.awaitAnotherTransactionBlocked();

            edit.commit();
            checkout.get(10, TimeUnit.SECONDS);
        }

        assertThat(stored(variant).getStockQuantity()).isEqualTo(3);
        assertThat(orderedUnitPrices(variant)).singleElement().satisfies(price ->
                assertThat(price).isEqualByComparingTo("12.00"));
    }

    // An admin counted against the 5 they saw and sets 10, while a checkout holds the variant. After the sale the
    // stock is 3, so the count is outdated: the change waits for the sale, is then rejected, and the sale's
    // reduction stays.
    @Test
    void aStockChange_duringACheckout_isRejected_andTheSaleStays() throws Exception {
        ProductVariant variant = createVariant(createProduct());
        Long productId = variant.getProduct().getId();
        UUID cartId = cartBuyingTwo(variant);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> checkout = holdOpen(() -> orderService.placeOrder(cartId, ORDER))) {
            Future<?> stock = executor.submit(
                    () -> adminVariantService.setStock(productId, variant.getId(), 5, 10));
            checkout.awaitAnotherTransactionBlocked();

            checkout.commit();
            assertThat(failureOf(stock)).isInstanceOf(ConflictException.class).hasMessageContaining("changed to 3");
        }

        assertThat(stored(variant).getStockQuantity()).isEqualTo(3);
        assertThat(orderedUnitPrices(variant)).hasSize(1);
    }

    // Two admins both counted against the 5 they saw. The second waits for the first, then finds 8 instead of 5
    // and is rejected: the first count stays.
    @Test
    void twoStockChangesAtOnce_onlyTheFirstApplies() throws Exception {
        ProductVariant variant = createVariant(createProduct());
        Long productId = variant.getProduct().getId();

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> first = holdOpen(
                        () -> adminVariantService.setStock(productId, variant.getId(), 5, 8))) {
            Future<?> second = executor.submit(
                    () -> adminVariantService.setStock(productId, variant.getId(), 5, 9));
            first.awaitAnotherTransactionBlocked();

            first.commit();
            assertThat(failureOf(second)).isInstanceOf(ConflictException.class).hasMessageContaining("changed to 8");
        }

        assertThat(stored(variant).getStockQuantity()).isEqualTo(8);
    }

    // A checkout that starts during the stock change waits, then checks against the new stock.
    @Test
    void aCheckout_duringAStockChange_seesTheNewStock() throws Exception {
        ProductVariant variant = createVariant(createProduct());
        Long productId = variant.getProduct().getId();
        UUID cartId = cartBuyingTwo(variant);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> stock = holdOpen(
                        () -> adminVariantService.setStock(productId, variant.getId(), 5, 1))) {
            Future<?> checkout = executor.submit(() -> orderService.placeOrder(cartId, ORDER));
            stock.awaitAnotherTransactionBlocked();

            stock.commit();
            assertThat(failureOf(checkout)).isInstanceOf(ConflictException.class).hasMessageContaining("Only 1");
        }

        assertThat(stored(variant).getStockQuantity()).isEqualTo(1);
        assertThat(orderedUnitPrices(variant)).isEmpty();
    }

    // A deactivation arrives while a checkout holds the variant: the sale completes, then the variant is inactive.
    @Test
    void aVariantDeactivation_duringACheckout_waitsForIt() throws Exception {
        ProductVariant variant = createVariant(createProduct());
        Long productId = variant.getProduct().getId();
        UUID cartId = cartBuyingTwo(variant);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> checkout = holdOpen(() -> orderService.placeOrder(cartId, ORDER))) {
            Future<?> deactivation = executor.submit(
                    () -> adminVariantService.setActive(productId, variant.getId(), false));
            checkout.awaitAnotherTransactionBlocked();

            checkout.commit();
            deactivation.get(10, TimeUnit.SECONDS);
        }

        ProductVariant stored = stored(variant);
        assertThat(stored.isActive()).isFalse();
        assertThat(stored.getStockQuantity()).isEqualTo(3);
        assertThat(orderedUnitPrices(variant)).hasSize(1);
    }

    // A checkout that starts during the deactivation waits, then finds the variant inactive: no sale.
    @Test
    void aCheckout_duringAVariantDeactivation_isRejected() throws Exception {
        ProductVariant variant = createVariant(createProduct());
        Long productId = variant.getProduct().getId();
        UUID cartId = cartBuyingTwo(variant);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivation = holdOpen(
                        () -> adminVariantService.setActive(productId, variant.getId(), false))) {
            Future<?> checkout = executor.submit(() -> orderService.placeOrder(cartId, ORDER));
            deactivation.awaitAnotherTransactionBlocked();

            deactivation.commit();
            assertThat(failureOf(checkout)).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("no longer available");
        }

        assertThat(stored(variant).getStockQuantity()).isEqualTo(5);
        assertThat(orderedUnitPrices(variant)).isEmpty();
    }

    // Product deactivation locks the product's existing variants, then the product. A variant created meanwhile
    // isn't among them, so creating a variant locks the product: it waits for the deactivation and adds the variant
    // to the now inactive product.
    @Test
    void aVariantCreation_duringAProductDeactivation_waitsForIt() throws Exception {
        Product product = createProduct();
        createVariant(product);
        String sku = unique("NEW");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivation = holdOpen(
                        () -> adminProductService.setActive(product.getId(), false))) {
            Future<?> creation = executor.submit(() -> adminVariantService.createVariant(product.getId(),
                    new CreateVariantRequest(sku, Map.of("color", "orange"), new BigDecimal("10.00"), 5)));
            deactivation.awaitAnotherTransactionBlocked();

            deactivation.commit();
            creation.get(10, TimeUnit.SECONDS);
        }

        assertThat(productRepository.findById(product.getId()).orElseThrow().isActive()).isFalse();
        assertThat(productVariantRepository.findByProductIdOrderByIdAsc(product.getId()))
                .extracting(ProductVariant::getSku).contains(sku);
    }

    // Product deactivation locks the product's variants, then the product. A variant created between those two
    // steps isn't among the locked variants, so a checkout of it doesn't wait on a variant lock. It must still not
    // sell based on the product's status from before the deactivation: checkout share-locks the products after the
    // variants, so it waits for the deactivation's product lock and then reads the product as inactive. The held
    // transaction here is a deactivation that has reached that point - the product locked and set inactive, the
    // checkout's variant not locked.
    @Test
    void aCheckout_ofAVariantTheDeactivationDidntLock_waitsForTheProductAndIsRejected() throws Exception {
        Product product = createProduct();
        ProductVariant variant = createVariant(product);
        UUID cartId = cartBuyingTwo(variant);

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivation = holdOpen(() -> {
                    Product locked = productRepository.lockById(product.getId()).orElseThrow();
                    locked.setActive(false);
                    productRepository.flush();
                    return null;
                })) {
            Future<?> checkout = executor.submit(() -> orderService.placeOrder(cartId, ORDER));
            deactivation.awaitAnotherTransactionBlocked();

            deactivation.commit();
            assertThat(failureOf(checkout)).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("no longer available");
        }

        assertThat(stored(variant).getStockQuantity()).isEqualTo(5);
        assertThat(orderedUnitPrices(variant)).isEmpty();
    }

    // An edit gives a variant the attributes another admin is creating a variant with. Both take the product lock,
    // so the creation waits for the edit, then finds the edited variant.
    @Test
    void anEditAndACreationGivingTheSameAttributesAtOnce_onlyTheFirstSucceeds() throws Exception {
        Product product = createProduct();
        ProductVariant variant = createVariant(product);
        Map<String, String> attributes = Map.of("color", "orange");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> edit = holdOpen(() -> adminVariantService.updateVariant(product.getId(),
                        variant.getId(), new VariantRequest(variant.getSku(), attributes, BigDecimal.TEN)))) {
            Future<?> creation = executor.submit(() -> adminVariantService.createVariant(product.getId(),
                    new CreateVariantRequest(unique("B"), attributes, BigDecimal.TEN, 1)));
            edit.awaitAnotherTransactionBlocked();

            edit.commit();
            assertThat(failureOf(creation)).isInstanceOf(ConflictException.class).hasMessageContaining("attributes");
        }

        assertThat(productVariantRepository.findByProductIdOrderByIdAsc(product.getId())).hasSize(1);
    }

    // Two variants of the same product with the same attributes: the product lock makes the second creation wait,
    // and it then finds the first one's variant.
    @Test
    void twoVariantsWithTheSameAttributesAtOnce_createOne() throws Exception {
        Product product = createProduct();
        Map<String, String> attributes = Map.of("color", "orange");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> first = holdOpen(() -> adminVariantService.createVariant(product.getId(),
                        new CreateVariantRequest(unique("A"), attributes, BigDecimal.TEN, 1)))) {
            Future<?> second = executor.submit(() -> adminVariantService.createVariant(product.getId(),
                    new CreateVariantRequest(unique("B"), attributes, BigDecimal.TEN, 1)));
            first.awaitAnotherTransactionBlocked();

            first.commit();
            assertThat(failureOf(second)).isInstanceOf(ConflictException.class).hasMessageContaining("attributes");
        }

        assertThat(productVariantRepository.findByProductIdOrderByIdAsc(product.getId())).hasSize(1);
    }

    // Two variants of different products with the same SKU (different products, so no shared product lock masks
    // the race): the unique constraint decides, and the loser gets a DataIntegrityViolationException. An edit to a
    // taken SKU ends at the same constraint and translation.
    @Test
    void twoVariantsWithTheSameSkuAtOnce_createOne() throws Exception {
        Product first = createProduct();
        Product second = createProduct();
        String sku = unique("SAME");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> firstCreation = holdOpen(() -> adminVariantService.createVariant(first.getId(),
                        new CreateVariantRequest(sku, Map.of(), BigDecimal.TEN, 1)))) {
            Future<?> secondCreation = executor.submit(() -> adminVariantService.createVariant(second.getId(),
                    new CreateVariantRequest(sku, Map.of(), BigDecimal.TEN, 1)));
            firstCreation.awaitAnotherTransactionBlocked();

            firstCreation.commit();
            Throwable failure = failureOf(secondCreation);
            assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
            // The real exception from PostgreSQL, not a hand-built one, is what the API answers with 409.
            assertThat(new GlobalExceptionHandler()
                    .handleDataIntegrityViolation((DataIntegrityViolationException) failure)
                    .getStatusCode().value()).isEqualTo(409);
        }

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM product_variants WHERE sku = ?",
                Integer.class, sku)).isEqualTo(1);
    }
}
