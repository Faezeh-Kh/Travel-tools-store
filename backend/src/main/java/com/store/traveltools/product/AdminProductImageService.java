package com.store.traveltools.product;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.ImageStorage;
import com.store.traveltools.media.ImageType;
import com.store.traveltools.media.ImageValidator;
import com.store.traveltools.media.MediaUrls;
import com.store.traveltools.product.dto.AdminProductImageResponse;
import com.store.traveltools.product.dto.ProductImagesRequest;

// A product's images: uploading one, removing one, and setting their order and alt texts. Each change reads and
// replaces the whole image list under the product's row lock - the same lock every other product change takes - so
// two changes run one after the other and none writes back a list another one changed meanwhile. The lock is the
// last in the order category -> variants -> product, and nothing else is locked here.
//
// Removing an image doesn't delete its file: orders placed earlier still show it (see ImageStorage).
@Service
@Transactional(readOnly = true)
public class AdminProductImageService {

    static final int MAX_IMAGES = 8;
    static final int MAX_ALT_LENGTH = 250;

    private final ProductRepository productRepository;
    private final ImageStorage imageStorage;
    private final MediaUrls mediaUrls;

    public AdminProductImageService(ProductRepository productRepository, ImageStorage imageStorage,
            MediaUrls mediaUrls) {
        this.productRepository = productRepository;
        this.imageStorage = imageStorage;
        this.mediaUrls = mediaUrls;
    }

    // The image is checked (and decoded) before the lock is taken, so a slow decode doesn't hold up other changes
    // of the product. The limit is checked under the lock: of two uploads to a product with 7 images, the second
    // sees 8 and is rejected. The file is written last, once the change can no longer be rejected; if the
    // transaction still rolls back, ImageStorage deletes it.
    @Transactional
    public List<AdminProductImageResponse> addImage(Long productId, byte[] content, String alt) {
        String normalizedAlt = normalizeAlt(alt, "alt");
        ImageType type = ImageValidator.validate(content);
        Product product = lock(productId);
        if (product.getImages().size() >= MAX_IMAGES) {
            throw new ConflictException("A product can have at most %d images.".formatted(MAX_IMAGES));
        }
        String file = imageStorage.store(content, type);
        List<ProductImage> images = new ArrayList<>(product.getImages());
        images.add(new ProductImage(file, normalizedAlt));
        product.setImages(images);
        productRepository.flush();
        return toResponses(product.getImages(), mediaUrls);
    }

    @Transactional
    public List<AdminProductImageResponse> removeImage(Long productId, String file) {
        Product product = lock(productId);
        List<ProductImage> images = new ArrayList<>(product.getImages());
        if (!images.removeIf(image -> image.file().equals(file))) {
            throw new NotFoundException("Image not found: " + file);
        }
        product.setImages(images);
        productRepository.flush();
        return toResponses(product.getImages(), mediaUrls);
    }

    // The request must name exactly the product's current images. A list that doesn't - an image uploaded or
    // removed since the admin loaded the product - is a 409 rather than silently adding or dropping images.
    @Transactional
    public List<AdminProductImageResponse> replaceImages(Long productId, ProductImagesRequest request) {
        List<ProductImage> requested = new ArrayList<>();
        Set<String> requestedFiles = new HashSet<>();
        for (int i = 0; i < request.images().size(); i++) {
            ProductImagesRequest.Image image = request.images().get(i);
            if (!requestedFiles.add(image.file())) {
                throw new FieldValidationException("images[%d].file".formatted(i), "Each image may appear once.");
            }
            requested.add(new ProductImage(image.file(), normalizeAlt(image.alt(), "images[%d].alt".formatted(i))));
        }
        Product product = lock(productId);
        Set<String> currentFiles = new HashSet<>(product.getImages().stream().map(ProductImage::file).toList());
        if (!currentFiles.equals(requestedFiles)) {
            throw new ConflictException("The product's images have changed; reload them and try again.");
        }
        product.setImages(requested);
        productRepository.flush();
        return toResponses(product.getImages(), mediaUrls);
    }

    // Also used for AdminProductResponse, so both show images the same way.
    static List<AdminProductImageResponse> toResponses(List<ProductImage> images, MediaUrls mediaUrls) {
        return images.stream()
                .map(image -> new AdminProductImageResponse(image.file(), mediaUrls.url(image.file()), image.alt()))
                .toList();
    }

    private Product lock(Long productId) {
        return productRepository.lockById(productId)
                .orElseThrow(() -> new NotFoundException("Product not found: " + productId));
    }

    // Blank means none; the storefront then uses the product's name.
    private static String normalizeAlt(String alt, String field) {
        if (alt == null || alt.isBlank()) {
            return null;
        }
        String stripped = alt.strip();
        if (stripped.length() > MAX_ALT_LENGTH) {
            throw new FieldValidationException(field,
                    "Alt text must be at most %d characters.".formatted(MAX_ALT_LENGTH));
        }
        return stripped;
    }
}
