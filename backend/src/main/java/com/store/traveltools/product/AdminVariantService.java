package com.store.traveltools.product;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.product.dto.AdminProductVariantResponse;
import com.store.traveltools.product.dto.CreateVariantRequest;
import com.store.traveltools.product.dto.VariantRequest;

// Variant management for admins. Variants are never deleted (carts and orders reference them); they are
// deactivated. New variants start active. A variant is always addressed through its product: one that belongs to
// another product is "not found".
//
// Locks follow the order in PROJECT.md (category -> variants -> product). Every change locks the variant row - the
// row checkout locks and reduces stock in - so no change writes back a stock value a checkout has just reduced.
// Creating a variant and editing one also lock the product, which makes the "no two variants of a product with the
// same attributes" check run one at a time per product.
@Service
@Transactional(readOnly = true)
public class AdminVariantService {

    // order_items.variant_description is VARCHAR(500); checkout stores ProductVariant.describe(attributes) there.
    // PostgreSQL counts characters (code points), not Java's UTF-16 units.
    static final int MAX_DESCRIPTION_LENGTH = 500;

    private final ProductRepository productRepository;
    private final ProductVariantRepository productVariantRepository;

    public AdminVariantService(ProductRepository productRepository,
            ProductVariantRepository productVariantRepository) {
        this.productRepository = productRepository;
        this.productVariantRepository = productVariantRepository;
    }

    public AdminProductVariantResponse getVariant(Long productId, Long variantId) {
        return toResponse(productVariantRepository.findById(variantId)
                .filter(variant -> variant.getProduct().getId().equals(productId))
                .orElseThrow(() -> notFound(variantId)));
    }

    // Locks the product (no variant exists yet), so a creation during a product deactivation waits for it.
    @Transactional
    public AdminProductVariantResponse createVariant(Long productId, CreateVariantRequest request) {
        Product product = productRepository.lockById(productId)
                .orElseThrow(() -> new NotFoundException("Product not found: " + productId));
        VariantRequest fields = request.fields();
        checkDescriptionLength(fields.attributes());
        if (productVariantRepository.existsBySku(fields.sku())) {
            throw skuTaken(fields.sku());
        }
        checkDistinctAttributes(productId, fields.attributes(), null);
        ProductVariant variant = new ProductVariant(product, fields.sku(), new LinkedHashMap<>(fields.attributes()),
                fields.price(), request.stockQuantity(), true);
        return toResponse(productVariantRepository.saveAndFlush(variant));
    }

    // Locks the variant, then its product (the PROJECT.md order).
    @Transactional
    public AdminProductVariantResponse updateVariant(Long productId, Long variantId, VariantRequest request) {
        ProductVariant variant = lock(productId, variantId);
        productRepository.lockById(productId);
        checkDescriptionLength(request.attributes());
        if (productVariantRepository.existsBySkuAndIdNot(request.sku(), variantId)) {
            throw skuTaken(request.sku());
        }
        checkDistinctAttributes(productId, request.attributes(), variantId);
        variant.update(request.sku(), new LinkedHashMap<>(request.attributes()), request.price());
        productVariantRepository.flush();
        return toResponse(variant);
    }

    // Replaces the stock with the counted value, but only if it is still the value the admin saw
    // (expectedStockQuantity); otherwise a checkout or another admin changed it in the meantime, and the count no
    // longer matches it, so it is a 409 and nothing changes. Checked under the variant lock, after any running
    // checkout of this variant has finished; the next checkout sees the new value.
    @Transactional
    public AdminProductVariantResponse setStock(Long productId, Long variantId, int expectedStockQuantity,
            int stockQuantity) {
        ProductVariant variant = lock(productId, variantId);
        if (variant.getStockQuantity() != expectedStockQuantity) {
            throw new ConflictException("The stock changed to %d since it was read as %d; check the count again."
                    .formatted(variant.getStockQuantity(), expectedStockQuantity));
        }
        variant.setStockQuantity(stockQuantity);
        productVariantRepository.flush();
        return toResponse(variant);
    }

    // Checkout checks the variant's status after locking it, so a checkout that starts after a deactivation
    // rejects the variant. Deactivating a product's last active variant leaves the product listed as unavailable.
    @Transactional
    public AdminProductVariantResponse setActive(Long productId, Long variantId, boolean active) {
        ProductVariant variant = lock(productId, variantId);
        variant.setActive(active);
        productVariantRepository.flush();
        return toResponse(variant);
    }

    private ProductVariant lock(Long productId, Long variantId) {
        return productVariantRepository.lockById(variantId)
                .filter(variant -> variant.getProduct().getId().equals(productId))
                .orElseThrow(() -> notFound(variantId));
    }

    private static void checkDescriptionLength(Map<String, String> attributes) {
        String description = ProductVariant.describe(attributes);
        int length = description.codePointCount(0, description.length());
        if (length > MAX_DESCRIPTION_LENGTH) {
            throw new FieldValidationException("attributes",
                    "Attributes are too long together: %d characters as \"name: value\" pairs, at most %d."
                            .formatted(length, MAX_DESCRIPTION_LENGTH));
        }
    }

    // Two variants with the same attributes would look identical in the storefront. Compared with all of the
    // product's variants, inactive ones too, so reactivating one can't create a duplicate either.
    private void checkDistinctAttributes(Long productId, Map<String, String> attributes, Long ownId) {
        boolean duplicate = productVariantRepository.findByProductIdOrderByIdAsc(productId).stream()
                .filter(other -> !other.getId().equals(ownId))
                .anyMatch(other -> other.getAttributes().equals(attributes));
        if (duplicate) {
            throw new ConflictException("Another variant of this product already has these attributes.");
        }
    }

    private static ConflictException skuTaken(String sku) {
        return new ConflictException("Another variant already uses the SKU %s.".formatted(sku));
    }

    private static NotFoundException notFound(Long variantId) {
        return new NotFoundException("Variant not found: " + variantId);
    }

    static AdminProductVariantResponse toResponse(ProductVariant variant) {
        return new AdminProductVariantResponse(variant.getId(), variant.getSku(), variant.getAttributes(),
                variant.getPrice(), variant.getStockQuantity(), variant.isActive());
    }
}
