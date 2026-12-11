package com.store.traveltools.category;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.category.dto.AdminCategoryResponse;
import com.store.traveltools.category.dto.CategoryRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.InvalidImageException;
import com.store.traveltools.media.TestImages;

// Against the real database: the rules depend on the uniqueness queries and on the products of a category. Each
// test's transaction is rolled back; stored() writes pending changes and reads the row back from the database.
@SpringBootTest
@Transactional
class AdminCategoryServiceTest extends AbstractIntegrationTest {

    @Autowired
    private AdminCategoryService adminCategoryService;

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
        return categoryRepository.save(new Category("Name " + slug, slug, "Fixture.", null, active));
    }

    private void createProduct(Category category, boolean active) {
        String slug = unique("test-product");
        jdbcTemplate.update("""
                INSERT INTO products (category_id, name, slug, short_description, description, images,
                        specifications, active)
                VALUES (?, ?, ?, 'Short.', 'Full.', '[]'::jsonb, '{}'::jsonb, ?)
                """, category.getId(), "Product " + slug, slug, active);
    }

    private Category stored(Long id) {
        entityManager.flush();
        entityManager.clear();
        return categoryRepository.findById(id).orElseThrow();
    }

    @Test
    void createCategory_storesIt_active_withoutAnImage() {
        String slug = unique("new-category");
        String name = "چراغ‌ها " + slug;

        AdminCategoryResponse created = adminCategoryService.createCategory(
                new CategoryRequest(name, slug, "Lamps and lanterns."));

        Category stored = stored(created.id());
        assertThat(stored.getName()).isEqualTo(name);
        assertThat(stored.getSlug()).isEqualTo(slug);
        assertThat(stored.getDescription()).isEqualTo("Lamps and lanterns.");
        assertThat(stored.getImageFile()).isNull();
        assertThat(stored.isActive()).isTrue();
        assertThat(created.active()).isTrue();
    }

    @Test
    void createCategory_rejectsATakenNameOrSlug_andCreatesNothing() {
        Category existing = createCategory(true);
        String freeSlug = unique("free-slug");
        String freeName = unique("Free name");

        assertThatThrownBy(() -> adminCategoryService.createCategory(
                new CategoryRequest(existing.getName(), freeSlug, "Fixture.")))
                .isInstanceOf(ConflictException.class).hasMessageContaining("named");
        assertThatThrownBy(() -> adminCategoryService.createCategory(
                new CategoryRequest(freeName, existing.getSlug(), "Fixture.")))
                .isInstanceOf(ConflictException.class).hasMessageContaining("slug");

        entityManager.flush();
        assertThat(categoryRepository.existsBySlug(freeSlug)).isFalse();
        assertThat(categoryRepository.existsByName(freeName)).isFalse();
    }

    // Names and slugs are unique across all categories: a deactivated one keeps its own, so reactivating it can
    // never collide.
    @Test
    void anInactiveCategory_stillReservesItsNameAndSlug() {
        Category inactive = createCategory(false);

        assertThatThrownBy(() -> adminCategoryService.createCategory(
                new CategoryRequest(inactive.getName(), unique("free-slug"), "Fixture.")))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> adminCategoryService.createCategory(
                new CategoryRequest(unique("Free name"), inactive.getSlug(), "Fixture.")))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void updateCategory_replacesTheEditableFields_andKeepsTheImageAndStatus() {
        Category category = categoryRepository.save(
                new Category(unique("Old name"), unique("old-slug"), "Old.", "old.jpg", false));
        String newName = unique("New name");
        String newSlug = unique("new-slug");

        adminCategoryService.updateCategory(category.getId(), new CategoryRequest(newName, newSlug, "New."));

        Category stored = stored(category.getId());
        assertThat(stored.getName()).isEqualTo(newName);
        assertThat(stored.getSlug()).isEqualTo(newSlug);
        assertThat(stored.getDescription()).isEqualTo("New.");
        assertThat(stored.getImageFile()).isEqualTo("old.jpg");
        assertThat(stored.isActive()).isFalse();
    }

    // Saving a category with its own name and slug unchanged is not a conflict with itself.
    @Test
    void updateCategory_keepingItsOwnNameAndSlug_isAllowed() {
        Category category = createCategory(true);

        adminCategoryService.updateCategory(category.getId(),
                new CategoryRequest(category.getName(), category.getSlug(), "A new description."));

        assertThat(stored(category.getId()).getDescription()).isEqualTo("A new description.");
    }

    @Test
    void updateCategory_rejectsANameOrSlugTakenByAnotherCategory_andChangesNothing() {
        Category category = createCategory(true);
        Category other = createCategory(true);
        // Copied first: category is the instance Hibernate manages, so it would show any change made before a throw.
        String originalName = category.getName();
        String originalSlug = category.getSlug();

        assertThatThrownBy(() -> adminCategoryService.updateCategory(category.getId(),
                new CategoryRequest(other.getName(), originalSlug, "Changed.")))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> adminCategoryService.updateCategory(category.getId(),
                new CategoryRequest(originalName, other.getSlug(), "Changed.")))
                .isInstanceOf(ConflictException.class);

        Category stored = stored(category.getId());
        assertThat(stored.getName()).isEqualTo(originalName);
        assertThat(stored.getSlug()).isEqualTo(originalSlug);
        assertThat(stored.getDescription()).isEqualTo("Fixture.");
    }

    @Test
    void unknownCategory_isNotFound() {
        assertThatThrownBy(() -> adminCategoryService.getCategory(Long.MAX_VALUE))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminCategoryService.updateCategory(Long.MAX_VALUE,
                new CategoryRequest("Name", "slug", "Fixture."))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminCategoryService.setActive(Long.MAX_VALUE, false))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminCategoryService.setImage(Long.MAX_VALUE, TestImages.png(5, 5)))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminCategoryService.removeImage(Long.MAX_VALUE))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void listCategories_includesInactiveOnes() {
        Category inactive = createCategory(false);

        assertThat(adminCategoryService.listCategories())
                .filteredOn(category -> category.id().equals(inactive.getId()))
                .singleElement().extracting(AdminCategoryResponse::active).isEqualTo(false);
    }

    // Inactive products don't count: they aren't on sale.
    @Test
    void deactivate_isAllowedWhenNoProductIsActive() {
        Category category = createCategory(true);
        createProduct(category, false);

        assertThat(adminCategoryService.setActive(category.getId(), false).active()).isFalse();
        assertThat(stored(category.getId()).isActive()).isFalse();
    }

    @Test
    void deactivate_isRejectedWhileAProductIsActive() {
        Category category = createCategory(true);
        createProduct(category, false);
        createProduct(category, true);

        assertThatThrownBy(() -> adminCategoryService.setActive(category.getId(), false))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("active products");
        assertThat(stored(category.getId()).isActive()).isTrue();
    }

    // Possible for categories set up before this rule (e.g. by hand); deactivating again changes nothing.
    @Test
    void deactivate_anAlreadyInactiveCategory_withActiveProducts_isANoOp() {
        Category category = createCategory(false);
        createProduct(category, true);

        assertThat(adminCategoryService.setActive(category.getId(), false).active()).isFalse();
    }

    @Test
    void activate_reactivatesAnInactiveCategory() {
        Category category = createCategory(false);

        assertThat(adminCategoryService.setActive(category.getId(), true).active()).isTrue();
        assertThat(stored(category.getId()).isActive()).isTrue();
    }

    @Test
    void setImage_storesTheFile_andReturnsItsUrl() {
        Category category = createCategory(true);
        byte[] webp = TestImages.webpLossy();

        AdminCategoryResponse response = adminCategoryService.setImage(category.getId(), webp);

        String file = stored(category.getId()).getImageFile();
        assertThat(file).matches("[0-9a-f-]{36}\\.webp");
        assertThat(MEDIA_DIR.resolve(file)).hasBinaryContent(webp);
        assertThat(response.imageUrl()).isEqualTo("/media/" + file);
    }

    // A new name for the new image, so a cached copy of the old one is never shown in its place.
    @Test
    void setImage_again_usesANewName_andKeepsTheOldFile() {
        Category category = createCategory(true);
        adminCategoryService.setImage(category.getId(), TestImages.png(5, 5));
        String first = stored(category.getId()).getImageFile();

        adminCategoryService.setImage(category.getId(), TestImages.png(6, 6));

        assertThat(stored(category.getId()).getImageFile()).isNotEqualTo(first);
        assertThat(MEDIA_DIR.resolve(first)).exists();
    }

    @Test
    void setImage_withAnInvalidImage_keepsTheCurrentOne() {
        Category category = createCategory(true);
        adminCategoryService.setImage(category.getId(), TestImages.png(5, 5));
        String current = stored(category.getId()).getImageFile();

        assertThatThrownBy(() -> adminCategoryService.setImage(category.getId(), "text".getBytes()))
                .isInstanceOf(InvalidImageException.class);
        assertThat(stored(category.getId()).getImageFile()).isEqualTo(current);
    }

    @Test
    void removeImage_clearsIt_keepsTheFile_andCanBeRepeated() {
        Category category = createCategory(true);
        adminCategoryService.setImage(category.getId(), TestImages.png(5, 5));
        String file = stored(category.getId()).getImageFile();

        assertThat(adminCategoryService.removeImage(category.getId()).imageUrl()).isNull();
        assertThat(adminCategoryService.removeImage(category.getId()).imageUrl()).isNull();

        assertThat(stored(category.getId()).getImageFile()).isNull();
        assertThat(MEDIA_DIR.resolve(file)).exists();
    }

    @Test
    void editingACategory_keepsItsImage() {
        Category category = createCategory(true);
        adminCategoryService.setImage(category.getId(), TestImages.png(5, 5));
        String file = stored(category.getId()).getImageFile();

        adminCategoryService.updateCategory(category.getId(),
                new CategoryRequest(unique("Renamed"), category.getSlug(), "Fixture."));

        assertThat(stored(category.getId()).getImageFile()).isEqualTo(file);
    }
}
