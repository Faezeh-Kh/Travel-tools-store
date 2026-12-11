package com.store.traveltools.product;

import java.util.LinkedHashMap;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.store.traveltools.category.Category;
import com.store.traveltools.category.CategoryRepository;
import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.MediaUrls;
import com.store.traveltools.product.dto.AdminProductResponse;
import com.store.traveltools.product.dto.AdminProductSearchRequest;
import com.store.traveltools.product.dto.AdminProductSummaryResponse;
import com.store.traveltools.product.dto.AdminProductVariantResponse;
import com.store.traveltools.product.dto.ProductRequest;

// Product management for admins. Products are never deleted (orders and carts reference them); they are
// deactivated. New products start inactive, so an admin can prepare one - even in a category that isn't active
// yet - before it appears in the storefront. An active product may have no active variant; the storefront then
// lists it as unavailable.
//
// Locks are always taken in the order category -> variants -> product (PROJECT.md), and every change locks the
// product row: Hibernate's UPDATE writes every column, so an unlocked change could write back fields another one
// changed meanwhile.
@Service
@Transactional(readOnly = true)
public class AdminProductService {

    private final ProductRepository productRepository;
    private final ProductVariantRepository productVariantRepository;
    private final CategoryRepository categoryRepository;
    private final MediaUrls mediaUrls;

    public AdminProductService(ProductRepository productRepository,
            ProductVariantRepository productVariantRepository, CategoryRepository categoryRepository,
            MediaUrls mediaUrls) {
        this.productRepository = productRepository;
        this.productVariantRepository = productVariantRepository;
        this.categoryRepository = categoryRepository;
        this.mediaUrls = mediaUrls;
    }

    public PageResponse<AdminProductSummaryResponse> listProducts(AdminProductSearchRequest request) {
        Page<Product> page = productRepository.findForAdmin(request.categoryId(), request.active(),
                PageRequest.of(request.page(), request.size()));
        List<AdminProductSummaryResponse> items = page.getContent().stream()
                .map(AdminProductService::toSummary)
                .toList();
        return new PageResponse<>(items, page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages());
    }

    public AdminProductResponse getProduct(Long id) {
        return toResponse(productRepository.findById(id).orElseThrow(() -> notFound(id)));
    }

    // Starts inactive, without images (AdminProductImageService adds them). No lock is needed: an inactive product
    // can be in any category.
    @Transactional
    public AdminProductResponse createProduct(ProductRequest request) {
        Category category = categoryRepository.findById(request.categoryId())
                .orElseThrow(AdminProductService::unknownCategory);
        if (productRepository.existsBySlug(request.slug())) {
            throw slugTaken(request.slug());
        }
        Product product = new Product(category, request.name(), request.slug(), request.shortDescription(),
                request.description(), List.of(), new LinkedHashMap<>(request.specifications()), false);
        return toResponse(productRepository.saveAndFlush(product));
    }

    // Locks the requested category before the product. An active product can't be moved into an inactive
    // category: a concurrent deactivation of that category holds the same lock while it checks for active
    // products, so one of the two always sees the other.
    @Transactional
    public AdminProductResponse updateProduct(Long id, ProductRequest request) {
        Category category = categoryRepository.lockById(request.categoryId())
                .orElseThrow(AdminProductService::unknownCategory);
        Product product = productRepository.lockById(id).orElseThrow(() -> notFound(id));
        boolean moving = !category.getId().equals(product.getCategory().getId());
        if (moving && product.isActive() && !category.isActive()) {
            throw new ConflictException("An active product can't be moved into an inactive category.");
        }
        if (productRepository.existsBySlugAndIdNot(request.slug(), id)) {
            throw slugTaken(request.slug());
        }
        product.update(category, request.name(), request.slug(), request.shortDescription(), request.description(),
                new LinkedHashMap<>(request.specifications()));
        productRepository.flush();
        return toResponse(product);
    }

    @Transactional
    public AdminProductResponse setActive(Long id, boolean active) {
        Product product = active ? activate(id) : deactivate(id);
        productRepository.flush();
        return toResponse(product);
    }

    // Locks the product's category, then the product, and requires an active category: a concurrent deactivation
    // of the category holds the same lock while it checks for active products.
    private Product activate(Long id) {
        // Only the id: loading the product here would make the locked read below return this unlocked copy.
        Long categoryId = productRepository.findCategoryIdById(id).orElseThrow(() -> notFound(id));
        Category category = categoryRepository.lockById(categoryId).orElseThrow(() -> notFound(id));
        Product product = productRepository.lockById(id).orElseThrow(() -> notFound(id));
        // The category was read before the locks; a move committed in between would leave the wrong one locked.
        if (!product.getCategory().getId().equals(categoryId)) {
            throw new ConflictException("The product was just moved to another category; please try again.");
        }
        if (!category.isActive()) {
            throw new ConflictException("Activate the product's category first.");
        }
        product.setActive(true);
        return product;
    }

    // Locks the product's variants (sorted by id, as checkout does), then the product. A checkout that already
    // holds a variant finishes first; one that starts later waits for the variant locks and then reads the
    // product as inactive.
    private Product deactivate(Long id) {
        productVariantRepository.lockAllByProductIdOrderById(id);
        Product product = productRepository.lockById(id).orElseThrow(() -> notFound(id));
        product.setActive(false);
        return product;
    }

    private static FieldValidationException unknownCategory() {
        return new FieldValidationException("categoryId", "Category not found.");
    }

    private static ConflictException slugTaken(String slug) {
        return new ConflictException("Another product already uses the slug %s.".formatted(slug));
    }

    private static NotFoundException notFound(Long id) {
        return new NotFoundException("Product not found: " + id);
    }

    private static AdminProductSummaryResponse toSummary(Product product) {
        return new AdminProductSummaryResponse(product.getId(), product.getName(), product.getSlug(),
                product.getCategory().getId(), product.getCategory().getName(), product.isActive(),
                product.getUpdatedAt());
    }

    private AdminProductResponse toResponse(Product product) {
        List<AdminProductVariantResponse> variants = productVariantRepository
                .findByProductIdOrderByIdAsc(product.getId()).stream()
                .map(variant -> new AdminProductVariantResponse(variant.getId(), variant.getSku(),
                        variant.getAttributes(), variant.getPrice(), variant.getStockQuantity(), variant.isActive()))
                .toList();
        Category category = product.getCategory();
        return new AdminProductResponse(product.getId(), product.getName(), product.getSlug(),
                product.getShortDescription(), product.getDescription(), category.getId(), category.getName(),
                category.isActive(), AdminProductImageService.toResponses(product.getImages(), mediaUrls),
                product.getSpecifications(), product.isActive(), product.getCreatedAt(),
                product.getUpdatedAt(), variants);
    }
}
