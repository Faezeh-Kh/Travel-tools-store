package com.store.traveltools.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.store.traveltools.AbstractIntegrationTest;
import com.store.traveltools.HeldTransaction;
import com.store.traveltools.cart.CartService;
import com.store.traveltools.cart.dto.AddCartItemRequest;
import com.store.traveltools.category.Category;
import com.store.traveltools.category.CategoryRepository;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.media.TestImages;
import com.store.traveltools.order.OrderService;
import com.store.traveltools.order.dto.OrderResponse;
import com.store.traveltools.order.dto.PlaceOrderRequest;
import com.store.traveltools.product.dto.AdminProductImageResponse;
import com.store.traveltools.product.dto.ProductImagesRequest;
import com.store.traveltools.product.dto.ProductRequest;

// Image changes whose transactions really commit or roll back, against the real database and media directory: what
// happens to the stored files, changes of the same product racing each other (HeldTransaction holds the first one
// open until the database reports the second one waiting for it), and an order's image after the product's images
// changed. No test transaction; each test creates its own rows.
@SpringBootTest
@AutoConfigureMockMvc
class AdminProductImageTransactionTest extends AbstractIntegrationTest {

    private static final PlaceOrderRequest ORDER = new PlaceOrderRequest("علی", "رضایی", "09121234567",
            "خیابان آزادی، پلاک ۱۰", "تهران", "1234567890", null);

    @Autowired
    private AdminProductImageService adminProductImageService;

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

    @Autowired
    private MockMvcTester mockMvc;

    private Product createProduct(int imageCount) {
        String slug = "image-tx-" + UUID.randomUUID().toString().substring(0, 8);
        Long categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, slug, description, active) VALUES (?, ?, 'Fixture.', TRUE) RETURNING id",
                Long.class, "Category " + slug, "category-" + slug);
        Category category = categoryRepository.findById(categoryId).orElseThrow();
        List<ProductImage> images = new ArrayList<>();
        for (int i = 1; i <= imageCount; i++) {
            images.add(new ProductImage("existing-" + i + ".webp", null));
        }
        return productRepository.save(new Product(category, "Lantern " + slug, slug, "Short.", "Full.", images,
                Map.of(), true));
    }

    private List<ProductImage> storedImages(Product product) {
        return productRepository.findById(product.getId()).orElseThrow().getImages();
    }

    private static List<String> mediaFiles() throws IOException {
        try (Stream<Path> files = Files.list(MEDIA_DIR)) {
            return files.map(path -> path.getFileName().toString()).toList();
        }
    }

    private <T> HeldTransaction<T> holdOpen(Supplier<T> firstRequest) throws InterruptedException {
        return HeldTransaction.start(transactionManager, jdbcTemplate, firstRequest);
    }

    private static <T> T resultOf(Future<T> request) throws Exception {
        return request.get(10, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(Future<?> request) throws InterruptedException, TimeoutException {
        try {
            request.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return e.getCause();
        }
        throw new AssertionError("Expected the request to fail, but it succeeded.");
    }

    private static String lastFile(List<AdminProductImageResponse> images) {
        return images.getLast().file();
    }

    // The upload itself succeeded and wrote its file, but the transaction it runs in fails afterwards: the product
    // is unchanged and the file is deleted again - that one only, not the file of the image committed before it.
    @Test
    void anUploadWhoseTransactionRollsBack_leavesNeitherTheImageNorItsFile() {
        Product product = createProduct(0);
        byte[] committedContent = TestImages.png(8, 8);
        String committed = lastFile(adminProductImageService.addImage(product.getId(), committedContent, null));
        AtomicReference<String> written = new AtomicReference<>();

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            written.set(lastFile(adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null)));
            assertThat(MEDIA_DIR.resolve(written.get())).exists();
            throw new IllegalStateException("a later step of the same transaction failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(MEDIA_DIR.resolve(written.get())).doesNotExist();
        assertThat(MEDIA_DIR.resolve(committed)).hasBinaryContent(committedContent);
        assertThat(storedImages(product)).extracting(ProductImage::file).containsExactly(committed);
    }

    // The database rejects the change only at COMMIT (a deferred constraint trigger, created for this test). Spring
    // reports such a commit failure as rolled back - the database said so - and the file is deleted. (A commit whose
    // outcome is unknown keeps the file; see ImageStorageTest.)
    @Test
    void anUploadTheDatabaseRejectsAtCommit_leavesNeitherTheImageNorItsFile() throws IOException {
        Product product = createProduct(1);
        List<String> filesBefore = mediaFiles();
        jdbcTemplate.execute("""
                CREATE FUNCTION test_fail_product_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'simulated failure at commit';
                END $$
                """);
        jdbcTemplate.execute("""
                CREATE CONSTRAINT TRIGGER test_fail_product_commit AFTER UPDATE ON products
                DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW WHEN (NEW.id = %d) EXECUTE FUNCTION test_fail_product_commit()
                """.formatted(product.getId()));
        try {
            assertThatThrownBy(() -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS test_fail_product_commit ON products");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS test_fail_product_commit()");
        }

        assertThat(mediaFiles()).containsExactlyInAnyOrderElementsOf(filesBefore);
        assertThat(storedImages(product)).extracting(ProductImage::file).containsExactly("existing-1.webp");
    }

    // A product with 7 images, two uploads at once. Each alone is allowed; together they would make 9. The second
    // waits for the product lock, then sees 8 images and is rejected - without writing its file.
    @Test
    void twoUploadsAtOnce_cannotExceedTheLimit() throws Exception {
        Product product = createProduct(7);
        List<String> filesBefore = mediaFiles();

        String first;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<List<AdminProductImageResponse>> upload = holdOpen(
                        () -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null))) {
            Future<?> second = executor.submit(
                    () -> adminProductImageService.addImage(product.getId(), TestImages.jpeg(5, 5), null));
            upload.awaitAnotherTransactionBlocked();

            first = lastFile(upload.commit());
            assertThat(failureOf(second)).isInstanceOf(ConflictException.class);
        }
        assertThat(storedImages(product)).hasSize(8).last().extracting(ProductImage::file).isEqualTo(first);
        List<String> expectedFiles = new ArrayList<>(filesBefore);
        expectedFiles.add(first);
        assertThat(mediaFiles()).containsExactlyInAnyOrderElementsOf(expectedFiles);
    }

    // Two uploads with room for both: both images are kept, neither overwrites the other's list.
    @Test
    void twoUploadsAtOnce_withRoomForBoth_keepBoth() throws Exception {
        Product product = createProduct(1);

        String first;
        String second;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<List<AdminProductImageResponse>> upload = holdOpen(
                        () -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), "first"))) {
            Future<List<AdminProductImageResponse>> other = executor.submit(
                    () -> adminProductImageService.addImage(product.getId(), TestImages.png(6, 6), "second"));
            upload.awaitAnotherTransactionBlocked();

            first = lastFile(upload.commit());
            second = lastFile(resultOf(other));
        }
        assertThat(storedImages(product)).containsExactly(new ProductImage("existing-1.webp", null),
                new ProductImage(first, "first"), new ProductImage(second, "second"));
    }

    // An upload while the admin reorders: the reorder commits first, the upload then appends to the new order.
    @Test
    void anUpload_duringAReorder_isAddedToTheNewOrder() throws Exception {
        Product product = createProduct(2);
        ProductImagesRequest reversed = new ProductImagesRequest(List.of(
                new ProductImagesRequest.Image("existing-2.webp", "now first"),
                new ProductImagesRequest.Image("existing-1.webp", null)));

        String uploaded;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> reorder = holdOpen(
                        () -> adminProductImageService.replaceImages(product.getId(), reversed))) {
            Future<List<AdminProductImageResponse>> upload = executor.submit(
                    () -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null));
            reorder.awaitAnotherTransactionBlocked();

            reorder.commit();
            uploaded = lastFile(resultOf(upload));
        }
        assertThat(storedImages(product)).containsExactly(new ProductImage("existing-2.webp", "now first"),
                new ProductImage("existing-1.webp", null), new ProductImage(uploaded, null));
    }

    // A reorder sent while an upload is running was built from the list without the new image: it is rejected
    // rather than dropping that image.
    @Test
    void aReorder_duringAnUpload_isRejected_andTheUploadedImageStays() throws Exception {
        Product product = createProduct(2);
        ProductImagesRequest reversed = new ProductImagesRequest(List.of(
                new ProductImagesRequest.Image("existing-2.webp", null),
                new ProductImagesRequest.Image("existing-1.webp", null)));

        String uploaded;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<List<AdminProductImageResponse>> upload = holdOpen(
                        () -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null))) {
            Future<?> reorder = executor.submit(
                    () -> adminProductImageService.replaceImages(product.getId(), reversed));
            upload.awaitAnotherTransactionBlocked();

            uploaded = lastFile(upload.commit());
            assertThat(failureOf(reorder)).isInstanceOf(ConflictException.class);
        }
        assertThat(storedImages(product)).extracting(ProductImage::file)
                .containsExactly("existing-1.webp", "existing-2.webp", uploaded);
    }

    @Test
    void aRemoval_duringAnUpload_keepsTheUploadedImage() throws Exception {
        Product product = createProduct(2);

        String uploaded;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<List<AdminProductImageResponse>> upload = holdOpen(
                        () -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null))) {
            Future<?> removal = executor.submit(
                    () -> adminProductImageService.removeImage(product.getId(), "existing-1.webp"));
            upload.awaitAnotherTransactionBlocked();

            uploaded = lastFile(upload.commit());
            resultOf(removal);
        }
        assertThat(storedImages(product)).extracting(ProductImage::file)
                .containsExactly("existing-2.webp", uploaded);
    }

    // Hibernate's UPDATE writes every column, images included. Both take the product lock, so the edit, waiting
    // for the upload, reads the new image list and writes it back unchanged.
    @Test
    void aProductEdit_duringAnUpload_keepsTheUploadedImage() throws Exception {
        Product product = createProduct(1);
        ProductRequest edit = new ProductRequest(product.getCategory().getId(), "Renamed", product.getSlug(),
                "Short.", "Full.", Map.of());

        String uploaded;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<List<AdminProductImageResponse>> upload = holdOpen(
                        () -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null))) {
            Future<?> update = executor.submit(() -> adminProductService.updateProduct(product.getId(), edit));
            upload.awaitAnotherTransactionBlocked();

            uploaded = lastFile(upload.commit());
            resultOf(update);
        }
        Product stored = productRepository.findById(product.getId()).orElseThrow();
        assertThat(stored.getName()).isEqualTo("Renamed");
        assertThat(stored.getImages()).extracting(ProductImage::file).containsExactly("existing-1.webp", uploaded);
    }

    @Test
    void anUpload_duringAProductEdit_keepsTheEdit() throws Exception {
        Product product = createProduct(1);
        ProductRequest edit = new ProductRequest(product.getCategory().getId(), "Renamed", product.getSlug(),
                "Short.", "Full.", Map.of());

        String uploaded;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
                HeldTransaction<?> update = holdOpen(() -> adminProductService.updateProduct(product.getId(), edit))) {
            Future<List<AdminProductImageResponse>> upload = executor.submit(
                    () -> adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null));
            update.awaitAnotherTransactionBlocked();

            update.commit();
            uploaded = lastFile(resultOf(upload));
        }
        Product stored = productRepository.findById(product.getId()).orElseThrow();
        assertThat(stored.getName()).isEqualTo("Renamed");
        assertThat(stored.getImages()).extracting(ProductImage::file).containsExactly("existing-1.webp", uploaded);
    }

    // An order keeps showing the main image it was placed with, after that image was replaced and removed: the
    // order stores the file's name, and the file is never deleted.
    @Test
    void anOrdersImage_staysAvailable_afterTheProductsImagesChange() {
        Product product = createProduct(0);
        ProductVariant variant = productVariantRepository.save(new ProductVariant(product, "IMG-" + UUID.randomUUID()
                .toString().substring(0, 8).toUpperCase(), Map.of(), new BigDecimal("10.00"), 5, true));
        String original = lastFile(adminProductImageService.addImage(product.getId(), TestImages.png(5, 5), null));
        UUID cartId = cartService.addItem(null, new AddCartItemRequest(variant.getId(), 1)).id();
        OrderResponse order = orderService.placeOrder(cartId, ORDER);

        adminProductImageService.addImage(product.getId(), TestImages.png(6, 6), null);
        adminProductImageService.removeImage(product.getId(), original);

        String orderImage = orderService.getOrder(order.accessToken()).items().getFirst()
                .productImage();
        assertThat(orderImage).isEqualTo("/media/" + original);
        assertThat(storedImages(product)).extracting(ProductImage::file).doesNotContain(original);
        assertThat(mockMvc.get().uri("/media/" + original)).hasStatusOk().hasContentType("image/png");
    }
}
