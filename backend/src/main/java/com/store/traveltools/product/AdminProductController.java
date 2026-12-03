package com.store.traveltools.product;

import java.net.URI;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.store.traveltools.common.OpenApiConfig;
import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.product.dto.AdminProductResponse;
import com.store.traveltools.product.dto.AdminProductSearchRequest;
import com.store.traveltools.product.dto.AdminProductSummaryResponse;
import com.store.traveltools.product.dto.ProductRequest;
import com.store.traveltools.product.dto.UpdateProductStatusRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

// Admin-only (SecurityConfig protects /api/admin/**). The storefront reads products from ProductController.
@RestController
@RequestMapping("/api/admin/products")
@SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
public class AdminProductController {

    private final AdminProductService adminProductService;

    public AdminProductController(AdminProductService adminProductService) {
        this.adminProductService = adminProductService;
    }

    @Operation(summary = "List products, including inactive ones",
            description = "Ordered by name. Optional filters: categoryId, active.")
    @GetMapping
    public PageResponse<AdminProductSummaryResponse> listProducts(
            @Valid @ModelAttribute AdminProductSearchRequest request) {
        return adminProductService.listProducts(request);
    }

    @Operation(summary = "Get a product with all of its variants")
    @GetMapping("/{id}")
    public AdminProductResponse getProduct(@PathVariable Long id) {
        return adminProductService.getProduct(id);
    }

    // @ResponseStatus only documents the 201 for springdoc; the ResponseEntity sets it.
    @Operation(summary = "Create a product",
            description = "Starts inactive, without images. An unknown categoryId is a 400 field error; a taken "
                    + "slug is a 409.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<AdminProductResponse> createProduct(@Valid @RequestBody ProductRequest request) {
        AdminProductResponse created = adminProductService.createProduct(request);
        return ResponseEntity.created(URI.create("/api/admin/products/" + created.id())).body(created);
    }

    @Operation(summary = "Replace a product's fields, including its category",
            description = "Changing the slug breaks existing storefront links. Moving an active product into an "
                    + "inactive category, or a slug taken by another product, is a 409. Images and the active "
                    + "flag are not changed.")
    @PutMapping("/{id}")
    public AdminProductResponse updateProduct(@PathVariable Long id, @Valid @RequestBody ProductRequest request) {
        return adminProductService.updateProduct(id, request);
    }

    @Operation(summary = "Activate or deactivate a product",
            description = "Activating requires an active category (409 otherwise). A product without an active "
                    + "variant can be active; the storefront lists it as unavailable.")
    @PatchMapping("/{id}")
    public AdminProductResponse updateProductStatus(@PathVariable Long id,
            @Valid @RequestBody UpdateProductStatusRequest request) {
        return adminProductService.setActive(id, request.active());
    }
}
