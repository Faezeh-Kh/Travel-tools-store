package com.store.traveltools.product;

import java.net.URI;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.store.traveltools.common.OpenApiConfig;
import com.store.traveltools.product.dto.AdminProductVariantResponse;
import com.store.traveltools.product.dto.CreateVariantRequest;
import com.store.traveltools.product.dto.UpdateStockRequest;
import com.store.traveltools.product.dto.UpdateVariantStatusRequest;
import com.store.traveltools.product.dto.VariantRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

// Admin-only (SecurityConfig protects /api/admin/**). A product's variants are listed by GET
// /api/admin/products/{productId}.
@RestController
@RequestMapping("/api/admin/products/{productId}/variants")
@SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
public class AdminVariantController {

    private final AdminVariantService adminVariantService;

    public AdminVariantController(AdminVariantService adminVariantService) {
        this.adminVariantService = adminVariantService;
    }

    @Operation(summary = "Get one variant", description = "404 if it doesn't belong to the product.")
    @GetMapping("/{variantId}")
    public AdminProductVariantResponse getVariant(@PathVariable Long productId, @PathVariable Long variantId) {
        return adminVariantService.getVariant(productId, variantId);
    }

    // @ResponseStatus only documents the 201 for springdoc; the ResponseEntity sets it.
    @Operation(summary = "Add a variant to a product",
            description = "Starts active. A taken SKU, or the same attributes as another variant of the product, "
                    + "is a 409.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<AdminProductVariantResponse> createVariant(@PathVariable Long productId,
            @Valid @RequestBody CreateVariantRequest request) {
        AdminProductVariantResponse created = adminVariantService.createVariant(productId, request);
        return ResponseEntity.created(URI.create("/api/admin/products/%d/variants/%d".formatted(productId,
                created.id()))).body(created);
    }

    @Operation(summary = "Replace a variant's SKU, attributes and price",
            description = "Stock and status are not changed. Carts show the new price; orders keep the price "
                    + "they were placed at.")
    @PutMapping("/{variantId}")
    public AdminProductVariantResponse updateVariant(@PathVariable Long productId, @PathVariable Long variantId,
            @Valid @RequestBody VariantRequest request) {
        return adminVariantService.updateVariant(productId, variantId, request);
    }

    @Operation(summary = "Set a variant's stock",
            description = "stockQuantity is the counted quantity and replaces the stored one, but only if the "
                    + "stored one still equals expectedStockQuantity (the value the admin saw). Otherwise a sale "
                    + "or another admin changed it meanwhile: 409, and nothing changes.")
    @PutMapping("/{variantId}/stock")
    public AdminProductVariantResponse setStock(@PathVariable Long productId, @PathVariable Long variantId,
            @Valid @RequestBody UpdateStockRequest request) {
        return adminVariantService.setStock(productId, variantId, request.expectedStockQuantity(),
                request.stockQuantity());
    }

    @Operation(summary = "Activate or deactivate a variant",
            description = "A product whose last active variant is deactivated stays listed, as unavailable.")
    @PatchMapping("/{variantId}")
    public AdminProductVariantResponse updateVariantStatus(@PathVariable Long productId,
            @PathVariable Long variantId, @Valid @RequestBody UpdateVariantStatusRequest request) {
        return adminVariantService.setActive(productId, variantId, request.active());
    }
}
