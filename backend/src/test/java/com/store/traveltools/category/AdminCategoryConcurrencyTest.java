package com.store.traveltools.category;

import static org.assertj.core.api.Assertions.assertThat;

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

import jakarta.persistence.EntityManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.HeldTransaction;
import com.store.traveltools.category.dto.CategoryRequest;
import com.store.traveltools.media.TestImages;

// Two admins changing categories at the same moment. No test transaction: each request runs in its own,
// independently committing transaction. The first request's transaction is held open (HeldTransaction) until the
// database reports the second one waiting for it, and only then commits. Each test creates its own categories.
@SpringBootTest
class AdminCategoryConcurrencyTest extends AbstractIntegrationTest {

    @Autowired
    private AdminCategoryService adminCategoryService;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Category createCategory() {
        String slug = unique("test-category");
        return categoryRepository.save(new Category("Name " + slug, slug, "Fixture.", null, true));
    }

    private <T> HeldTransaction<T> holdOpen(Supplier<T> firstRequest) throws InterruptedException {
        return HeldTransaction.start(transactionManager, jdbcTemplate, firstRequest);
    }

    private Category stored(Category category) {
        return categoryRepository.findById(category.getId()).orElseThrow();
    }

    private static Throwable failureOf(Future<?> request) throws InterruptedException, TimeoutException {
        try {
            request.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return e.getCause();
        }
        throw new AssertionError("Expected the request to fail, but it succeeded.");
    }

    // An edit (PUT) is in progress when a deactivation arrives. Hibernate writes every column of the row, so an
    // edit that read the category before the deactivation committed would write active = true back. The edit holds
    // the row lock, so the deactivation waits, then sees the edit; both changes survive.
    @Test
    void aDeactivationDuringAnEdit_isKept() throws Exception {
        Category category = createCategory();
        String newSlug = unique("edited");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> edit = holdOpen(() -> adminCategoryService.updateCategory(category.getId(),
                        new CategoryRequest("Edited " + newSlug, newSlug, "Edited.")))) {
            Future<?> deactivate = executor.submit(() -> adminCategoryService.setActive(category.getId(), false));
            edit.awaitAnotherTransactionBlocked();

            edit.commit();
            deactivate.get(10, TimeUnit.SECONDS);
        }

        Category stored = stored(category);
        assertThat(stored.getSlug()).isEqualTo(newSlug);
        assertThat(stored.isActive()).isFalse();
    }

    // The other order: a deactivation is in progress when an edit arrives. An edit that read the category before
    // the deactivation committed would write active = true back; it must wait and read the deactivated row.
    @Test
    void anEditDuringADeactivation_keepsTheCategoryInactive() throws Exception {
        Category category = createCategory();
        String newSlug = unique("edited");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> deactivate = holdOpen(
                        () -> adminCategoryService.setActive(category.getId(), false))) {
            Future<?> edit = executor.submit(() -> adminCategoryService.updateCategory(category.getId(),
                    new CategoryRequest("Edited " + newSlug, newSlug, "Edited.")));
            deactivate.awaitAnotherTransactionBlocked();

            deactivate.commit();
            edit.get(10, TimeUnit.SECONDS);
        }

        Category stored = stored(category);
        assertThat(stored.getSlug()).isEqualTo(newSlug);
        assertThat(stored.isActive()).isFalse();
    }

    // Two categories are given the same slug at the same moment. Both pass the "already used?" check, because
    // neither sees the other's uncommitted change, so the unique constraint decides - and for an edit the UPDATE
    // only runs at commit. That failure must still be a DataIntegrityViolationException (409, see
    // AdminUserControllerTest), not an unexpected exception (500).
    @Test
    void twoCategoriesGivenTheSameSlugAtOnce_onlyOneGetsIt() throws Exception {
        Category first = createCategory();
        Category second = createCategory();
        String slug = unique("wanted");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> firstEdit = holdOpen(() -> {
                    var result = adminCategoryService.updateCategory(first.getId(),
                            new CategoryRequest(first.getName(), slug, "Fixture."));
                    entityManager.flush(); // writes the new slug now, so the second edit meets it in the index
                    return result;
                })) {
            Future<?> secondEdit = executor.submit(() -> adminCategoryService.updateCategory(second.getId(),
                    new CategoryRequest(second.getName(), slug, "Fixture.")));
            firstEdit.awaitAnotherTransactionBlocked();

            firstEdit.commit();
            assertThat(failureOf(secondEdit)).isInstanceOf(DataIntegrityViolationException.class);
        }

        assertThat(stored(first).getSlug()).isEqualTo(slug);
        assertThat(stored(second).getSlug()).isEqualTo(second.getSlug());
    }

    // An edit that read the category before the new image committed would write the old (empty) image back.
    @Test
    void anEditDuringAnImageUpload_keepsTheNewImage() throws Exception {
        Category category = createCategory();
        String newSlug = unique("edited");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> upload = holdOpen(
                        () -> adminCategoryService.setImage(category.getId(), TestImages.png(5, 5)))) {
            Future<?> edit = executor.submit(() -> adminCategoryService.updateCategory(category.getId(),
                    new CategoryRequest("Edited " + newSlug, newSlug, "Edited.")));
            upload.awaitAnotherTransactionBlocked();

            upload.commit();
            edit.get(10, TimeUnit.SECONDS);
        }

        Category stored = stored(category);
        assertThat(stored.getSlug()).isEqualTo(newSlug);
        assertThat(stored.getImageFile()).endsWith(".png");
    }
}
