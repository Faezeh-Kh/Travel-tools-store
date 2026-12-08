package com.store.traveltools.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.category.CategoryRepository;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.product.dto.AdminProductVariantResponse;
import com.store.traveltools.product.dto.CreateVariantRequest;
import com.store.traveltools.product.dto.VariantRequest;

// Against the real database: the rules depend on the SKU constraint and on the product's other variants. Each
// test's transaction is rolled back; stored() writes pending changes and reads the row back from the database.
@SpringBootTest
@Transactional
class AdminVariantServiceTest extends AbstractIntegrationTest {

    @Autowired
    private AdminVariantService adminVariantService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private ProductVariantRepository productVariantRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private Product createProduct(boolean active) {
        String slug = unique("test-category").toLowerCase();
        Long categoryId = jdbcTemplate.queryForObject("""
                INSERT INTO categories (name, slug, description, active) VALUES (?, ?, 'Fixture.', TRUE) RETURNING id
                """, Long.class, "Name " + slug, slug);
        return productRepository.save(new Product(categoryRepository.findById(categoryId).orElseThrow(),
                "Lantern", unique("test-product").toLowerCase(), "Short.", "Full.", List.of(), Map.of(), active));
    }

    private ProductVariant createVariant(Product product, Map<String, String> attributes, boolean active) {
        return productVariantRepository.save(new ProductVariant(product, unique("SKU"), attributes,
                new BigDecimal("10.00"), 5, active));
    }

    private static CreateVariantRequest create(String sku, Map<String, String> attributes) {
        return new CreateVariantRequest(sku, attributes, new BigDecimal("25.50"), 7);
    }

    private ProductVariant stored(Long id) {
        entityManager.flush();
        entityManager.clear();
        return productVariantRepository.findById(id).orElseThrow();
    }

    @Test
    void createVariant_storesIt_active() {
        Product product = createProduct(true);
        String sku = unique("LAN");

        AdminProductVariantResponse created = adminVariantService.createVariant(product.getId(),
                create(sku, Map.of("رنگ", "سبز")));

        ProductVariant stored = stored(created.id());
        assertThat(stored.getProduct().getId()).isEqualTo(product.getId());
        assertThat(stored.getSku()).isEqualTo(sku);
        assertThat(stored.getAttributes()).isEqualTo(Map.of("رنگ", "سبز"));
        assertThat(stored.getPrice()).isEqualByComparingTo("25.50");
        assertThat(stored.getStockQuantity()).isEqualTo(7);
        assertThat(stored.isActive()).isTrue();
    }

    // A draft product can be prepared with its variants before it is activated.
    @Test
    void createVariant_forAnInactiveProduct_isAllowed() {
        Product draft = createProduct(false);

        AdminProductVariantResponse created = adminVariantService.createVariant(draft.getId(),
                create(unique("LAN"), Map.of()));

        assertThat(stored(created.id()).isActive()).isTrue();
    }

    @Test
    void createVariant_unknownProduct_isNotFound() {
        assertThatThrownBy(() -> adminVariantService.createVariant(Long.MAX_VALUE, create(unique("LAN"), Map.of())))
                .isInstanceOf(NotFoundException.class);
    }

    // SKUs are unique across all products.
    @Test
    void createVariant_skuTakenByAnyProduct_isAConflict() {
        ProductVariant elsewhere = createVariant(createProduct(true), Map.of(), true);
        Product product = createProduct(true);

        assertThatThrownBy(() -> adminVariantService.createVariant(product.getId(),
                create(elsewhere.getSku(), Map.of("size", "L"))))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("SKU");
        entityManager.flush();
        assertThat(productVariantRepository.findByProductIdOrderByIdAsc(product.getId())).isEmpty();
    }

    // Compared with inactive variants too, so reactivating one can't create a duplicate either. The order of the
    // attributes doesn't matter.
    @Test
    void createVariant_withTheAttributesOfAnotherVariantOfTheProduct_isAConflict() {
        Product product = createProduct(true);
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("color", "green");
        attributes.put("size", "L");
        createVariant(product, attributes, false);

        Map<String, String> sameInOtherOrder = new LinkedHashMap<>();
        sameInOtherOrder.put("size", "L");
        sameInOtherOrder.put("color", "green");
        assertThatThrownBy(() -> adminVariantService.createVariant(product.getId(),
                create(unique("LAN"), sameInOtherOrder)))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("attributes");
    }

    @Test
    void theSameAttributes_onAnotherProduct_areAllowed() {
        createVariant(createProduct(true), Map.of("color", "green"), true);
        Product product = createProduct(true);

        AdminProductVariantResponse created = adminVariantService.createVariant(product.getId(),
                create(unique("LAN"), Map.of("color", "green")));

        assertThat(stored(created.id()).getAttributes()).isEqualTo(Map.of("color", "green"));
    }

    // An order stores the attributes as one text of at most 500 characters; longer ones would make checkout fail.
    // Several attributes count with their separators: "a: x، b: y" is 4 + 2 + 4 characters.
    @Test
    void attributesLongerThanAnOrderCanStore_areAFieldError() {
        Product product = createProduct(true);
        Map<String, String> atTheLimit = new LinkedHashMap<>();
        atTheLimit.put("a", "x".repeat(246)); // 3 + 246
        atTheLimit.put("b", "y".repeat(246)); // + 2 + 3 + 246 = 500
        Map<String, String> tooLong = new LinkedHashMap<>(atTheLimit);
        tooLong.put("b", "y".repeat(247));

        adminVariantService.createVariant(product.getId(), create(unique("LAN"), atTheLimit));
        assertThatThrownBy(() -> adminVariantService.createVariant(product.getId(), create(unique("LAN"), tooLong)))
                .isInstanceOf(FieldValidationException.class)
                .extracting(ex -> ((FieldValidationException) ex).getField()).isEqualTo("attributes");
    }

    // PostgreSQL's VARCHAR(500) counts characters. A character outside the Basic Multilingual Plane (here an emoji)
    // is one character there, but two Java chars: the limit must count it once.
    @Test
    void theDescriptionLimit_countsCharacters_notJavaChars() {
        Product product = createProduct(true);
        String tent = "\uD83C\uDFD5"; // one character, two Java chars
        Map<String, String> atTheLimit = Map.of("k", tent.repeat(250) + "v".repeat(247)); // 3 + 250 + 247 = 500

        AdminProductVariantResponse created = adminVariantService.createVariant(product.getId(),
                create(unique("LAN"), atTheLimit));

        assertThat(stored(created.id()).getAttributes()).isEqualTo(atTheLimit);
    }

    // Edits are held to the same limit, and a rejected edit leaves the variant as it was.
    @Test
    void updateVariant_withAttributesTooLongTogether_isRejected_andChangesNothing() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of("color", "green"), true);
        String originalSku = variant.getSku();

        assertThatThrownBy(() -> adminVariantService.updateVariant(product.getId(), variant.getId(),
                new VariantRequest(unique("NEW"), Map.of("k", "v".repeat(498)), new BigDecimal("1.00"))))
                .isInstanceOf(FieldValidationException.class);

        ProductVariant stored = stored(variant.getId());
        assertThat(stored.getSku()).isEqualTo(originalSku);
        assertThat(stored.getAttributes()).isEqualTo(Map.of("color", "green"));
    }

    @Test
    void updateVariant_replacesSkuAttributesAndPrice_andKeepsStockAndStatus() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of("color", "green"), false);
        String newSku = unique("NEW");

        adminVariantService.updateVariant(product.getId(), variant.getId(),
                new VariantRequest(newSku, Map.of("color", "orange"), new BigDecimal("12.25")));

        ProductVariant stored = stored(variant.getId());
        assertThat(stored.getSku()).isEqualTo(newSku);
        assertThat(stored.getAttributes()).isEqualTo(Map.of("color", "orange"));
        assertThat(stored.getPrice()).isEqualByComparingTo("12.25");
        assertThat(stored.getStockQuantity()).isEqualTo(5);
        assertThat(stored.isActive()).isFalse();
    }

    // Keeping its own SKU and attributes is not a conflict with itself.
    @Test
    void updateVariant_keepingItsOwnSkuAndAttributes_isAllowed() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of("color", "green"), true);

        adminVariantService.updateVariant(product.getId(), variant.getId(),
                new VariantRequest(variant.getSku(), Map.of("color", "green"), new BigDecimal("99.00")));

        assertThat(stored(variant.getId()).getPrice()).isEqualByComparingTo("99.00");
    }

    @Test
    void updateVariant_toAnotherVariantsSkuOrAttributes_isAConflict_andChangesNothing() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of("color", "green"), true);
        ProductVariant other = createVariant(product, Map.of("color", "orange"), true);
        // Copied first: variant is the instance Hibernate manages, so it would show any change made before a throw.
        String originalSku = variant.getSku();

        assertThatThrownBy(() -> adminVariantService.updateVariant(product.getId(), variant.getId(),
                new VariantRequest(other.getSku(), Map.of("color", "green"), new BigDecimal("1.00"))))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> adminVariantService.updateVariant(product.getId(), variant.getId(),
                new VariantRequest(originalSku, Map.of("color", "orange"), new BigDecimal("1.00"))))
                .isInstanceOf(ConflictException.class);

        ProductVariant stored = stored(variant.getId());
        assertThat(stored.getSku()).isEqualTo(originalSku);
        assertThat(stored.getAttributes()).isEqualTo(Map.of("color", "green"));
        assertThat(stored.getPrice()).isEqualByComparingTo("10.00");
    }

    // Only the stock changes; zero is a valid count too.
    @Test
    void setStock_replacesTheStock_whenItIsStillTheExpectedValue_andChangesNothingElse() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of("color", "green"), false);

        assertThat(adminVariantService.setStock(product.getId(), variant.getId(), 5, 12).stockQuantity())
                .isEqualTo(12);
        ProductVariant stored = stored(variant.getId());
        assertThat(stored.getStockQuantity()).isEqualTo(12);
        assertThat(stored.getSku()).isEqualTo(variant.getSku());
        assertThat(stored.getAttributes()).isEqualTo(Map.of("color", "green"));
        assertThat(stored.getPrice()).isEqualByComparingTo("10.00");
        assertThat(stored.isActive()).isFalse();

        adminVariantService.setStock(product.getId(), variant.getId(), 12, 0);
        assertThat(stored(variant.getId()).getStockQuantity()).isZero();
    }

    // The stored stock differs from the value the admin counted against (a sale or another admin in between):
    // the count is outdated, so nothing changes.
    @Test
    void setStock_whenTheStockChangedSinceItWasRead_isAConflict_andChangesNothing() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of(), true);

        assertThatThrownBy(() -> adminVariantService.setStock(product.getId(), variant.getId(), 4, 12))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("changed to 5");

        assertThat(stored(variant.getId()).getStockQuantity()).isEqualTo(5);
    }

    @Test
    void setActive_deactivatesAndReactivates_evenTheProductsLastActiveVariant() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of(), true);

        assertThat(adminVariantService.setActive(product.getId(), variant.getId(), false).active()).isFalse();
        ProductVariant stored = stored(variant.getId());
        assertThat(stored.isActive()).isFalse();
        assertThat(stored.getStockQuantity()).isEqualTo(5);
        assertThat(stored.getPrice()).isEqualByComparingTo("10.00");
        assertThat(productRepository.findById(product.getId()).orElseThrow().isActive()).isTrue();

        assertThat(adminVariantService.setActive(product.getId(), variant.getId(), true).active()).isTrue();
        assertThat(stored(variant.getId()).isActive()).isTrue();
    }

    // A variant is only reachable through its own product.
    @Test
    void aVariantOfAnotherProduct_isNotFound_andUnchanged() {
        Product product = createProduct(true);
        ProductVariant elsewhere = createVariant(createProduct(true), Map.of("color", "green"), true);
        Long otherId = elsewhere.getId();
        String originalSku = elsewhere.getSku();

        assertThatThrownBy(() -> adminVariantService.getVariant(product.getId(), otherId))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminVariantService.updateVariant(product.getId(), otherId,
                new VariantRequest(unique("X"), Map.of(), BigDecimal.ONE))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminVariantService.setStock(product.getId(), otherId, 5, 0))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminVariantService.setActive(product.getId(), otherId, false))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminVariantService.getVariant(product.getId(), Long.MAX_VALUE))
                .isInstanceOf(NotFoundException.class);

        ProductVariant stored = stored(otherId);
        assertThat(stored.getSku()).isEqualTo(originalSku);
        assertThat(stored.getAttributes()).isEqualTo(Map.of("color", "green"));
        assertThat(stored.getPrice()).isEqualByComparingTo("10.00");
        assertThat(stored.getStockQuantity()).isEqualTo(5);
        assertThat(stored.isActive()).isTrue();
    }

    @Test
    void getVariant_returnsIt() {
        Product product = createProduct(true);
        ProductVariant variant = createVariant(product, Map.of("size", "S"), false);

        AdminProductVariantResponse response = adminVariantService.getVariant(product.getId(), variant.getId());

        assertThat(response.sku()).isEqualTo(variant.getSku());
        assertThat(response.attributes()).isEqualTo(Map.of("size", "S"));
        assertThat(response.active()).isFalse();
    }
}
