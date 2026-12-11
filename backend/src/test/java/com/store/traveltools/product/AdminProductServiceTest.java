package com.store.traveltools.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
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
import com.store.traveltools.category.Category;
import com.store.traveltools.category.CategoryRepository;
import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.product.dto.AdminProductResponse;
import com.store.traveltools.product.dto.AdminProductSearchRequest;
import com.store.traveltools.product.dto.AdminProductSummaryResponse;
import com.store.traveltools.product.dto.ProductRequest;

// Against the real database: the rules depend on the categories, the uniqueness queries and the variants. Each
// test's transaction is rolled back; stored() writes pending changes and reads the row back from the database.
@SpringBootTest
@Transactional
class AdminProductServiceTest extends AbstractIntegrationTest {

    @Autowired
    private AdminProductService adminProductService;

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
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Category createCategory(boolean active) {
        String slug = unique("test-category");
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO categories (name, slug, description, active) VALUES (?, ?, 'Fixture.', ?) RETURNING id
                """, Long.class, "Name " + slug, slug, active);
        return categoryRepository.findById(id).orElseThrow();
    }

    private Product createProduct(Category category, String name, boolean active) {
        return productRepository.save(new Product(category, name, unique("test-product"), "Short.", "Full.",
                List.of(new ProductImage("image.jpg", "A lantern")), Map.of("weight", "1 kg"), active));
    }

    private Product createProduct(Category category, boolean active) {
        return createProduct(category, unique("Product"), active);
    }

    private ProductRequest request(Category category, String slug) {
        return new ProductRequest(category.getId(), "Lantern " + slug, slug, "A bright lantern.",
                "A bright lantern for camping.", Map.of("weight", "300 g"));
    }

    private Product stored(Long id) {
        entityManager.flush();
        entityManager.clear();
        return productRepository.findById(id).orElseThrow();
    }

    @Test
    void createProduct_storesIt_inactive_withoutImages() {
        Category category = createCategory(true);
        String slug = unique("lantern");

        AdminProductResponse created = adminProductService.createProduct(request(category, slug));

        Product stored = stored(created.id());
        assertThat(stored.getName()).isEqualTo("Lantern " + slug);
        assertThat(stored.getSlug()).isEqualTo(slug);
        assertThat(stored.getShortDescription()).isEqualTo("A bright lantern.");
        assertThat(stored.getDescription()).isEqualTo("A bright lantern for camping.");
        assertThat(stored.getCategory().getId()).isEqualTo(category.getId());
        assertThat(stored.getSpecifications()).isEqualTo(Map.of("weight", "300 g"));
        assertThat(stored.getImages()).isEmpty();
        assertThat(stored.isActive()).isFalse();
        assertThat(created.variants()).isEmpty();
    }

    // A new category can be filled with products before it is activated.
    @Test
    void createProduct_inAnInactiveCategory_isAllowed() {
        Category inactive = createCategory(false);

        AdminProductResponse created = adminProductService.createProduct(request(inactive, unique("lantern")));

        assertThat(stored(created.id()).getCategory().getId()).isEqualTo(inactive.getId());
    }

    @Test
    void createProduct_unknownCategory_isAFieldError() {
        ProductRequest request = new ProductRequest(Long.MAX_VALUE, "Lantern", unique("lantern"), "Short.", "Full.",
                Map.of());

        assertThatThrownBy(() -> adminProductService.createProduct(request))
                .isInstanceOf(FieldValidationException.class)
                .extracting(ex -> ((FieldValidationException) ex).getField()).isEqualTo("categoryId");
    }

    @Test
    void createProduct_takenSlug_isAConflict_andCreatesNothing() {
        Category category = createCategory(true);
        Product existing = createProduct(category, true);
        long productsBefore = productRepository.count();

        assertThatThrownBy(() -> adminProductService.createProduct(request(category, existing.getSlug())))
                .isInstanceOf(ConflictException.class);
        entityManager.flush();
        assertThat(productRepository.count()).isEqualTo(productsBefore);
    }

    @Test
    void updateProduct_replacesTheFields_andKeepsTheImagesAndStatus() {
        Category category = createCategory(true);
        Category otherCategory = createCategory(true);
        Product product = createProduct(category, true);
        String newSlug = unique("new-slug");

        adminProductService.updateProduct(product.getId(), new ProductRequest(otherCategory.getId(), "New name",
                newSlug, "New short.", "New full.", Map.of("color", "green")));

        Product stored = stored(product.getId());
        assertThat(stored.getCategory().getId()).isEqualTo(otherCategory.getId());
        assertThat(stored.getName()).isEqualTo("New name");
        assertThat(stored.getSlug()).isEqualTo(newSlug);
        assertThat(stored.getShortDescription()).isEqualTo("New short.");
        assertThat(stored.getDescription()).isEqualTo("New full.");
        assertThat(stored.getSpecifications()).isEqualTo(Map.of("color", "green"));
        assertThat(stored.getImages()).containsExactly(new ProductImage("image.jpg", "A lantern"));
        assertThat(stored.isActive()).isTrue();
    }

    @Test
    void updateProduct_keepingItsOwnSlug_isAllowed_butAnotherProductsSlugIsAConflict() {
        Category category = createCategory(true);
        Product product = createProduct(category, true);
        Product other = createProduct(category, true);
        // Copied first: product is the instance Hibernate manages, so it would show any change made before a throw.
        String originalSlug = product.getSlug();

        adminProductService.updateProduct(product.getId(), request(category, originalSlug));
        assertThatThrownBy(() -> adminProductService.updateProduct(product.getId(),
                request(category, other.getSlug())))
                .isInstanceOf(ConflictException.class);

        assertThat(stored(product.getId()).getSlug()).isEqualTo(originalSlug);
    }

    // An active product must not end up in a hidden category.
    @Test
    void updateProduct_movingAnActiveProductIntoAnInactiveCategory_isRejected_andChangesNothing() {
        Category category = createCategory(true);
        Category inactive = createCategory(false);
        Product product = createProduct(category, true);
        // Copied first: product is the instance Hibernate manages, so it would show any change made before a throw.
        String originalName = product.getName();

        assertThatThrownBy(() -> adminProductService.updateProduct(product.getId(),
                request(inactive, product.getSlug())))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("inactive category");

        Product stored = stored(product.getId());
        assertThat(stored.getCategory().getId()).isEqualTo(category.getId());
        assertThat(stored.getName()).isEqualTo(originalName);
    }

    @Test
    void updateProduct_movingAnInactiveProductIntoAnInactiveCategory_isAllowed() {
        Product product = createProduct(createCategory(true), false);
        Category inactive = createCategory(false);

        adminProductService.updateProduct(product.getId(), request(inactive, product.getSlug()));

        assertThat(stored(product.getId()).getCategory().getId()).isEqualTo(inactive.getId());
    }

    // Possible for data from before these rules (e.g. set up by hand). Editing such a product without moving it
    // must still work.
    @Test
    void updateProduct_ofAnActiveProductAlreadyInAnInactiveCategory_withoutMovingIt_isAllowed() {
        Category inactive = createCategory(false);
        Product product = createProduct(inactive, true);

        adminProductService.updateProduct(product.getId(), request(inactive, product.getSlug()));

        assertThat(stored(product.getId()).getName()).isEqualTo("Lantern " + product.getSlug());
    }

    @Test
    void unknownProductOrCategory() {
        Category category = createCategory(true);
        Product product = createProduct(category, true);

        assertThatThrownBy(() -> adminProductService.getProduct(Long.MAX_VALUE)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminProductService.updateProduct(Long.MAX_VALUE, request(category, unique("s"))))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminProductService.setActive(Long.MAX_VALUE, true))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminProductService.setActive(Long.MAX_VALUE, false))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminProductService.updateProduct(product.getId(), new ProductRequest(
                Long.MAX_VALUE, "Name", product.getSlug(), "Short.", "Full.", Map.of())))
                .isInstanceOf(FieldValidationException.class);
    }

    // Decision: an active product needs no active variant; the storefront lists it as unavailable.
    @Test
    void activate_inAnActiveCategory_worksEvenWithoutVariants() {
        Product product = createProduct(createCategory(true), false);

        assertThat(adminProductService.setActive(product.getId(), true).active()).isTrue();
        assertThat(stored(product.getId()).isActive()).isTrue();
    }

    @Test
    void activate_inAnInactiveCategory_isRejected() {
        Product product = createProduct(createCategory(false), false);

        assertThatThrownBy(() -> adminProductService.setActive(product.getId(), true))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("category first");
        assertThat(stored(product.getId()).isActive()).isFalse();
    }

    @Test
    void deactivate_hidesTheProduct_andLeavesItsVariantsAsTheyAre() {
        Product product = createProduct(createCategory(true), true);
        ProductVariant variant = productVariantRepository.save(
                new ProductVariant(product, unique("SKU"), Map.of(), new BigDecimal("10.00"), 5, true));

        assertThat(adminProductService.setActive(product.getId(), false).active()).isFalse();

        assertThat(stored(product.getId()).isActive()).isFalse();
        assertThat(productVariantRepository.findById(variant.getId()).orElseThrow().isActive()).isTrue();
    }

    @Test
    void getProduct_includesAllVariants_inIdOrder_andTheCategory() {
        Category category = createCategory(true);
        Product product = createProduct(category, true);
        ProductVariant first = productVariantRepository.save(
                new ProductVariant(product, unique("SKU"), Map.of("size", "S"), new BigDecimal("10.00"), 5, true));
        ProductVariant second = productVariantRepository.save(
                new ProductVariant(product, unique("SKU"), Map.of("size", "L"), new BigDecimal("12.50"), 0, false));

        AdminProductResponse response = adminProductService.getProduct(product.getId());

        assertThat(response.categoryId()).isEqualTo(category.getId());
        assertThat(response.categoryName()).isEqualTo(category.getName());
        assertThat(response.categoryActive()).isTrue();
        assertThat(response.variants()).extracting(variant -> variant.id())
                .containsExactly(first.getId(), second.getId());
        assertThat(response.variants().get(1).active()).isFalse();
        assertThat(response.variants().get(1).price()).isEqualByComparingTo("12.50");
    }

    // Scoped to a fixture category, so seed products don't affect the result.
    @Test
    void listProducts_filtersByCategoryAndStatus_ordersByName_andPages() {
        Category category = createCategory(true);
        Product b = createProduct(category, "B " + unique("p"), true);
        Product a = createProduct(category, "A " + unique("p"), true);
        Product c = createProduct(category, "C " + unique("p"), false);
        createProduct(createCategory(true), "A " + unique("elsewhere"), true);

        PageResponse<AdminProductSummaryResponse> all = adminProductService.listProducts(
                new AdminProductSearchRequest(category.getId(), null, 0, 20));
        assertThat(all.items()).extracting(AdminProductSummaryResponse::id)
                .containsExactly(a.getId(), b.getId(), c.getId());
        assertThat(all.items().get(0).categoryName()).isEqualTo(category.getName());

        PageResponse<AdminProductSummaryResponse> inactive = adminProductService.listProducts(
                new AdminProductSearchRequest(category.getId(), false, 0, 20));
        assertThat(inactive.items()).extracting(AdminProductSummaryResponse::id).containsExactly(c.getId());

        PageResponse<AdminProductSummaryResponse> secondPage = adminProductService.listProducts(
                new AdminProductSearchRequest(category.getId(), null, 1, 2));
        assertThat(secondPage.items()).extracting(AdminProductSummaryResponse::id).containsExactly(c.getId());
        assertThat(secondPage.totalElements()).isEqualTo(3);
        assertThat(secondPage.totalPages()).isEqualTo(2);
    }

    // Names aren't unique. Ties are ordered by id, so paging through them never repeats or skips a product.
    @Test
    void listProducts_ordersProductsWithTheSameNameById() {
        Category category = createCategory(true);
        Product first = createProduct(category, "Lantern", true);
        Product second = createProduct(category, "Lantern", true);
        Product third = createProduct(category, "Lantern", true);

        List<Long> pagedIds = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            adminProductService.listProducts(new AdminProductSearchRequest(category.getId(), null, page, 1))
                    .items().forEach(item -> pagedIds.add(item.id()));
        }

        assertThat(pagedIds).containsExactly(first.getId(), second.getId(), third.getId());
    }
}
