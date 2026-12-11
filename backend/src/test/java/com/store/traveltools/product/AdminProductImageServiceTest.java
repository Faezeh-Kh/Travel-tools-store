package com.store.traveltools.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.category.Category;
import com.store.traveltools.category.CategoryRepository;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.InvalidImageException;
import com.store.traveltools.media.TestImages;
import com.store.traveltools.product.dto.AdminProductImageResponse;
import com.store.traveltools.product.dto.ProductImagesRequest;
import com.store.traveltools.product.dto.ProductRequest;

// Against the real database and the test run's media directory. Each test's transaction is rolled back, which also
// deletes the files it stored (ImageStorage); what happens on commit, rollback and concurrent changes is covered by
// AdminProductImageTransactionTest.
@SpringBootTest
@Transactional
class AdminProductImageServiceTest extends AbstractIntegrationTest {

    private static final String URL_PREFIX = "/media/";

    @Autowired
    private AdminProductImageService adminProductImageService;

    @Autowired
    private AdminProductService adminProductService;

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    private Product createProduct(List<ProductImage> images) {
        String slug = "image-test-" + UUID.randomUUID().toString().substring(0, 8);
        Long categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, slug, description, active) VALUES (?, ?, 'Fixture.', TRUE) RETURNING id",
                Long.class, "Category " + slug, "category-" + slug);
        Category category = categoryRepository.findById(categoryId).orElseThrow();
        return productRepository.saveAndFlush(new Product(category, "Lantern " + slug, slug, "Short.", "Full.",
                images, Map.of(), true));
    }

    private Product createProduct(int imageCount) {
        List<ProductImage> images = new ArrayList<>();
        for (int i = 1; i <= imageCount; i++) {
            images.add(new ProductImage("existing-" + i + ".webp", null));
        }
        return createProduct(images);
    }

    // Writes pending changes and reads the product back from the database.
    private List<ProductImage> storedImages(Long productId) {
        entityManager.flush();
        entityManager.clear();
        return productRepository.findById(productId).orElseThrow().getImages();
    }

    private static long mediaFileCount() throws IOException {
        try (Stream<Path> files = Files.list(MEDIA_DIR)) {
            return files.count();
        }
    }

    @Test
    void addImage_storesTheFile_andAppendsItWithItsAltText() {
        Product product = createProduct(1);
        byte[] png = TestImages.png(30, 20);

        List<AdminProductImageResponse> images = adminProductImageService.addImage(product.getId(), png,
                "  فانوس روشن  ");

        assertThat(images).hasSize(2);
        AdminProductImageResponse added = images.get(1);
        assertThat(added.file()).matches("[0-9a-f-]{36}\\.png");
        assertThat(added.url()).isEqualTo(URL_PREFIX + added.file());
        assertThat(added.alt()).isEqualTo("فانوس روشن");
        assertThat(MEDIA_DIR.resolve(added.file())).hasBinaryContent(png);
        assertThat(storedImages(product.getId())).containsExactly(new ProductImage("existing-1.webp", null),
                new ProductImage(added.file(), "فانوس روشن"));
    }

    // The format comes from the content: the controller passes only bytes, so a PNG named photo.jpg is stored as a
    // .png (AdminProductImageControllerTest checks that the name and declared type are ignored).
    @Test
    void addImage_namesTheFileAfterTheDetectedFormat() {
        Product product = createProduct(0);

        assertThat(adminProductImageService.addImage(product.getId(), TestImages.webpLossy(), null).get(0).file())
                .endsWith(".webp");
        assertThat(adminProductImageService.addImage(product.getId(), TestImages.jpeg(5, 5), null).get(1).file())
                .endsWith(".jpg");
    }

    @Test
    void theFirstImage_isTheMainImage_inTheStorefront() {
        Product product = createProduct(0);

        String file = adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), "جلو").get(0).file();
        adminProductImageService.addImage(product.getId(), TestImages.png(6, 6), null);
        entityManager.flush();

        var detail = productService.getActiveProductBySlug(product.getSlug());
        assertThat(detail.images()).hasSize(2);
        assertThat(detail.images().get(0).url()).isEqualTo(URL_PREFIX + file);
        assertThat(detail.images().get(0).alt()).isEqualTo("جلو");
        assertThat(detail.images().get(1).alt()).isNull();
    }

    @Test
    void altText_blankMeansNone_andUpTo250CharactersAreAccepted() {
        Product product = createProduct(0);

        assertThat(adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), "   ").get(0).alt())
                .isNull();
        assertThat(adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), "a".repeat(250))
                .get(1).alt()).hasSize(250);
    }

    @Test
    void altText_over250Characters_isRejected_beforeAnythingIsStored() throws IOException {
        Product product = createProduct(0);
        long files = mediaFileCount();

        assertThatThrownBy(() -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5),
                "a".repeat(251)))
                .isInstanceOfSatisfying(FieldValidationException.class,
                        e -> assertThat(e.getField()).isEqualTo("alt"));
        assertThat(mediaFileCount()).isEqualTo(files);
        assertThat(storedImages(product.getId())).isEmpty();
    }

    @Test
    void anInvalidImage_isRejected_andChangesNothing() throws IOException {
        Product product = createProduct(1);
        long files = mediaFileCount();

        assertThatThrownBy(() -> adminProductImageService.addImage(product.getId(), "text".getBytes(), null))
                .isInstanceOf(InvalidImageException.class);
        assertThat(mediaFileCount()).isEqualTo(files);
        assertThat(storedImages(product.getId())).hasSize(1);
    }

    @Test
    void anEighthImage_isAccepted_andANinthIsRejected_withoutStoringItsFile() throws IOException {
        Product product = createProduct(7);
        adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null);
        long files = mediaFileCount();

        assertThatThrownBy(() -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("at most 8 images");
        assertThat(mediaFileCount()).isEqualTo(files);
        assertThat(storedImages(product.getId())).hasSize(8);
    }

    @Test
    void anUnknownProduct_is404_andStoresNoFile() throws IOException {
        long files = mediaFileCount();

        assertThatThrownBy(() -> adminProductImageService.addImage(Long.MAX_VALUE, TestImages.png(5, 5), null))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminProductImageService.removeImage(Long.MAX_VALUE, "a.webp"))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminProductImageService.replaceImages(Long.MAX_VALUE,
                new ProductImagesRequest(List.of())))
                .isInstanceOf(NotFoundException.class);
        assertThat(mediaFileCount()).isEqualTo(files);
    }

    // Orders placed earlier may show the image, so its file stays (AdminProductImageTransactionTest checks this
    // with a real order).
    @Test
    void removeImage_dropsItFromTheProduct_butKeepsTheFile() {
        Product product = createProduct(0);
        String first = adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null).get(0).file();
        String second = adminProductImageService.addImage(product.getId(), TestImages.png(6, 6), null).get(1).file();

        List<AdminProductImageResponse> images = adminProductImageService.removeImage(product.getId(), first);

        assertThat(images).extracting(AdminProductImageResponse::file).containsExactly(second);
        assertThat(storedImages(product.getId())).extracting(ProductImage::file).containsExactly(second);
        assertThat(MEDIA_DIR.resolve(first)).exists();
    }

    @Test
    void removeImage_ofAFileTheProductDoesNotHave_is404() {
        Product product = createProduct(1);

        assertThatThrownBy(() -> adminProductImageService.removeImage(product.getId(), "other.webp"))
                .isInstanceOf(NotFoundException.class);
        assertThat(storedImages(product.getId())).hasSize(1);
    }

    @Test
    void replaceImages_setsTheOrderAndAltTexts() {
        Product product = createProduct(3);

        List<AdminProductImageResponse> images = adminProductImageService.replaceImages(product.getId(),
                new ProductImagesRequest(List.of(
                        new ProductImagesRequest.Image("existing-3.webp", " از بالا "),
                        new ProductImagesRequest.Image("existing-1.webp", null),
                        new ProductImagesRequest.Image("existing-2.webp", "  "))));

        assertThat(images).extracting(AdminProductImageResponse::file)
                .containsExactly("existing-3.webp", "existing-1.webp", "existing-2.webp");
        assertThat(storedImages(product.getId())).containsExactly(new ProductImage("existing-3.webp", "از بالا"),
                new ProductImage("existing-1.webp", null), new ProductImage("existing-2.webp", null));
    }

    // The admin's list was loaded before another change: an image missing from it, an unknown one, or one too many.
    @Test
    void replaceImages_withAListThatDoesNotMatchTheProductsImages_is409_andChangesNothing() {
        Product product = createProduct(2);
        List<ProductImage> before = storedImages(product.getId());

        for (List<String> files : List.of(
                List.of("existing-1.webp"),
                List.of("existing-1.webp", "existing-2.webp", "existing-3.webp"),
                List.of("existing-1.webp", "unknown.webp"),
                List.<String>of())) {
            ProductImagesRequest request = new ProductImagesRequest(
                    files.stream().map(file -> new ProductImagesRequest.Image(file, null)).toList());
            assertThatThrownBy(() -> adminProductImageService.replaceImages(product.getId(), request))
                    .as(files.toString())
                    .isInstanceOf(ConflictException.class);
        }
        assertThat(storedImages(product.getId())).isEqualTo(before);
    }

    // File names are public (they are in the storefront's URLs), so one product's image can be named in a request
    // about another.
    @Test
    void anImageOfAnotherProduct_canNeitherBeRemovedNorListed() {
        Product product = createProduct(List.of(new ProductImage("own.webp", null)));
        Product other = createProduct(List.of(new ProductImage("others.webp", null)));

        assertThatThrownBy(() -> adminProductImageService.removeImage(product.getId(), "others.webp"))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> adminProductImageService.replaceImages(product.getId(),
                new ProductImagesRequest(List.of(new ProductImagesRequest.Image("others.webp", null)))))
                .isInstanceOf(ConflictException.class);
        assertThat(storedImages(product.getId())).extracting(ProductImage::file).containsExactly("own.webp");
        assertThat(storedImages(other.getId())).extracting(ProductImage::file).containsExactly("others.webp");
    }

    // The product list reads the main image in SQL, the other responses in Java.
    @Test
    void afterAReorder_theProductListShowsTheNewMainImage() {
        Product product = createProduct(2);

        adminProductImageService.replaceImages(product.getId(), new ProductImagesRequest(List.of(
                new ProductImagesRequest.Image("existing-2.webp", null),
                new ProductImagesRequest.Image("existing-1.webp", null))));

        assertThat(productRepository.search(product.getName(), null, false, null, PageRequest.of(0, 10)))
                .singleElement().extracting(ProductRepository.ProductCatalogRow::getPrimaryImage)
                .isEqualTo("existing-2.webp");
    }

    @Test
    void replaceImages_namingAnImageTwice_isAFieldError() {
        Product product = createProduct(2);

        assertThatThrownBy(() -> adminProductImageService.replaceImages(product.getId(), new ProductImagesRequest(
                List.of(new ProductImagesRequest.Image("existing-1.webp", null),
                        new ProductImagesRequest.Image("existing-1.webp", null)))))
                .isInstanceOfSatisfying(FieldValidationException.class,
                        e -> assertThat(e.getField()).isEqualTo("images[1].file"));
    }

    @Test
    void replaceImages_withAnAltTextOver250Characters_isAFieldError() {
        Product product = createProduct(1);

        assertThatThrownBy(() -> adminProductImageService.replaceImages(product.getId(), new ProductImagesRequest(
                List.of(new ProductImagesRequest.Image("existing-1.webp", "a".repeat(251))))))
                .isInstanceOfSatisfying(FieldValidationException.class,
                        e -> assertThat(e.getField()).isEqualTo("images[0].alt"));
    }

    // A product edit replaces the descriptive fields; the images have their own endpoints and stay as they are.
    @Test
    void editingTheProduct_keepsItsImages() {
        Product product = createProduct(2);

        adminProductService.updateProduct(product.getId(), new ProductRequest(product.getCategory().getId(),
                "Renamed", product.getSlug(), "Short.", "Full.", Map.of()));

        assertThat(storedImages(product.getId())).extracting(ProductImage::file)
                .containsExactly("existing-1.webp", "existing-2.webp");
    }

    @Test
    void theAdminProductResponse_listsTheImagesWithTheirFileUrlAndAltText() {
        Product product = createProduct(List.of(new ProductImage("a.webp", "جلو"), new ProductImage("b.png", null)));

        assertThat(adminProductService.getProduct(product.getId()).images()).containsExactly(
                new AdminProductImageResponse("a.webp", URL_PREFIX + "a.webp", "جلو"),
                new AdminProductImageResponse("b.png", URL_PREFIX + "b.png", null));
    }

    // The database's own limit, in case a change ever bypasses the service's check.
    @Test
    void theDatabase_rejectsMoreThanEightImages() {
        Product product = createProduct(0);
        String nine = "[" + String.join(", ", Collections.nCopies(9, "{\"file\": \"x.webp\", \"alt\": null}")) + "]";

        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE products SET images = ?::jsonb WHERE id = ?", nine,
                product.getId()))
                .hasMessageContaining("chk_products_images");
    }
}
