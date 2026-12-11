package com.store.traveltools.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.store.traveltools.AbstractIntegrationTest;

// V10 rewrites existing rows, which the other tests never see: their database is migrated before they add any.
// These migrate a schema of their own to V9, add rows as older versions stored them, and then apply V10.
//
// Before V10 nothing but the development seed ever stored an image (there was no upload, and V4 removed the V2
// samples' placeholder paths), always as "/images/products/<file>" or "/images/categories/<file>". Those, plus
// empty values, are the only formats V10 has to understand.
@SpringBootTest
class ImageFileNamesMigrationTest extends AbstractIntegrationTest {

    private static final String SCHEMA = "image_migration_test";
    private static final Path DEV_MEDIA = Path.of("dev-media");

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long categoryId;

    @BeforeEach
    void migrateToV9_andAddACategory() {
        dropSchema();
        Flyway.configure().dataSource(dataSource).schemas(SCHEMA).locations("classpath:db/migration")
                .target("9").load().migrate();
        categoryId = insertCategory("no-image", null);
    }

    @AfterEach
    void dropSchema() {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    private void applyV10(String... locations) {
        Flyway.configure().dataSource(dataSource).schemas(SCHEMA).locations(locations).load().migrate();
    }

    private Long insertCategory(String slug, String imageUrl) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO image_migration_test.categories (name, slug, description, image_url)
                VALUES (?, ?, 'Fixture.', ?) RETURNING id
                """, Long.class, "Name " + slug, slug, imageUrl);
    }

    private void insertProduct(String slug, String images) {
        jdbcTemplate.update("""
                INSERT INTO image_migration_test.products
                    (category_id, name, slug, short_description, description, images)
                VALUES (?, ?, ?, 'Short.', 'Full.', ?::jsonb)
                """, categoryId, slug, slug, images);
    }

    // An order of the given product with one item per image.
    private void insertOrder(String productSlug, String... images) {
        Long orderId = jdbcTemplate.queryForObject("""
                INSERT INTO image_migration_test.orders (status, first_name, last_name, phone_number, address, city,
                    postal_code, total_price)
                VALUES ('PENDING', 'a', 'b', '09121234567', 'c', 'd', '1234567890', 10) RETURNING id
                """, Long.class);
        Long variantId = jdbcTemplate.queryForObject("""
                INSERT INTO image_migration_test.product_variants (product_id, sku, price)
                SELECT id, 'SKU-' || id, 10 FROM image_migration_test.products WHERE slug = ? RETURNING id
                """, Long.class, productSlug);
        for (String image : images) {
            jdbcTemplate.update("""
                    INSERT INTO image_migration_test.order_items (order_id, product_id, product_variant_id,
                        product_name, variant_description, product_image, sku, quantity, unit_price, total_price)
                    SELECT ?, product_id, id, 'Name', '', ?, sku, 1, 10, 10
                    FROM image_migration_test.product_variants WHERE id = ?
                    """, orderId, image, variantId);
        }
    }

    private List<String> orderImages() {
        return jdbcTemplate.queryForList("SELECT product_image FROM image_migration_test.order_items ORDER BY id",
                String.class);
    }

    private void assertImages(String slug, String expectedJson) {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT images = ?::jsonb FROM image_migration_test.products WHERE slug = ?",
                Boolean.class, expectedJson, slug)).as("images of " + slug).isTrue();
    }

    private String categoryImage(Long id) {
        return jdbcTemplate.queryForObject("SELECT image_file FROM image_migration_test.categories WHERE id = ?",
                String.class, id);
    }

    private static List<String> devMediaFiles(String folder) throws IOException {
        try (Stream<Path> files = Files.list(DEV_MEDIA.resolve(folder))) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }

    @Test
    void v10_turnsStoredPathsIntoFileNames_inProductsCategoriesAndOrders() {
        insertProduct("two-images", "[\"/images/products/B.2.webp\", \"/images/products/A.jpg\"]");
        insertProduct("bare-name", "[\"C.png\"]");
        insertProduct("no-images", "[]");
        Long withImage = insertCategory("with-image", "/images/categories/shelter.webp");
        insertOrder("two-images", "/images/products/B.2.webp", null);

        applyV10("classpath:db/migration");

        assertImages("two-images", "[{\"file\": \"B.2.webp\", \"alt\": null}, {\"file\": \"A.jpg\", \"alt\": null}]");
        assertImages("bare-name", "[{\"file\": \"C.png\", \"alt\": null}]");
        assertImages("no-images", "[]");
        assertThat(categoryImage(withImage)).isEqualTo("shelter.webp");
        assertThat(categoryImage(categoryId)).isNull();
        assertThat(orderImages()).containsExactly("B.2.webp", null);
    }

    // A development database from before V10: its rows name files that moved from the frontend to dev-media. After
    // V10 and the current seed, every name in the database - those of old orders too - is a file the dev profile
    // serves.
    @Test
    void aDevelopmentDatabase_refersOnlyToExistingFiles_afterV10AndTheSeed() throws IOException {
        List<String> productFiles = devMediaFiles("products");
        List<String> categoryFiles = devMediaFiles("categories");
        // Both folders are served under the same URL, and V10 drops the folder from the stored paths.
        assertThat(productFiles).isNotEmpty().doesNotContainAnyElementsOf(categoryFiles);
        for (String file : productFiles) {
            String slug = "old-" + file.toLowerCase();
            insertProduct(slug, "[\"/images/products/" + file + "\"]");
            insertOrder(slug, "/images/products/" + file);
        }
        for (String file : categoryFiles) {
            insertCategory("old-" + file, "/images/categories/" + file);
        }

        applyV10("classpath:db/migration", "classpath:db/seed");

        List<String> served = new ArrayList<>(productFiles);
        served.addAll(categoryFiles);
        assertThat(orderImages()).containsExactlyElementsOf(productFiles);
        assertThat(jdbcTemplate.queryForList("""
                SELECT image_file FROM image_migration_test.categories WHERE image_file IS NOT NULL
                UNION ALL
                SELECT image ->> 'file' FROM image_migration_test.products, jsonb_array_elements(images) AS image
                """, String.class))
                .hasSizeGreaterThan(served.size()) // the old rows and the seed's own
                .isSubsetOf(served);
    }
}
