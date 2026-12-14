package com.store.traveltools.category;

import java.io.IOException;
import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.store.traveltools.category.dto.AdminCategoryResponse;
import com.store.traveltools.category.dto.CategoryRequest;
import com.store.traveltools.category.dto.UpdateCategoryStatusRequest;
import com.store.traveltools.common.OpenApiConfig;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

// Admin-only (SecurityConfig protects /api/admin/**). The storefront reads categories from CategoryController.
@RestController
@RequestMapping("/api/admin/categories")
@SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
public class AdminCategoryController {

    private final AdminCategoryService adminCategoryService;

    public AdminCategoryController(AdminCategoryService adminCategoryService) {
        this.adminCategoryService = adminCategoryService;
    }

    @Operation(summary = "List all categories, including inactive ones")
    @GetMapping
    public List<AdminCategoryResponse> listCategories() {
        return adminCategoryService.listCategories();
    }

    @GetMapping("/{id}")
    public AdminCategoryResponse getCategory(@PathVariable Long id) {
        return adminCategoryService.getCategory(id);
    }

    // @ResponseStatus only documents the 201 for springdoc; the ResponseEntity sets it.
    @Operation(summary = "Create a category", description = "Starts active. A taken name or slug is a 409.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<AdminCategoryResponse> createCategory(@Valid @RequestBody CategoryRequest request) {
        AdminCategoryResponse created = adminCategoryService.createCategory(request);
        return ResponseEntity.created(URI.create("/api/admin/categories/" + created.id())).body(created);
    }

    @Operation(summary = "Replace a category's name, slug and description",
            description = "Changing the slug breaks existing storefront links to the category. A name or slug "
                    + "taken by another category is a 409.")
    @PutMapping("/{id}")
    public AdminCategoryResponse updateCategory(@PathVariable Long id, @Valid @RequestBody CategoryRequest request) {
        return adminCategoryService.updateCategory(id, request);
    }

    @Operation(summary = "Activate or deactivate a category",
            description = "Deactivating is a 409 while any of the category's products is active.")
    @PatchMapping("/{id}")
    public AdminCategoryResponse updateCategoryStatus(@PathVariable Long id,
            @Valid @RequestBody UpdateCategoryStatusRequest request) {
        return adminCategoryService.setActive(id, request.active());
    }

    @Operation(summary = "Upload the category's image, replacing any previous one",
            description = "multipart/form-data with the image in \"file\". JPEG, PNG or WebP (not animated), at most 5 MB and "
                    + "4096 x 4096 pixels: a larger file is a 413, another format a 415, an empty, damaged or "
                    + "oversized image a 400. The storefront uses the category's name as the image's alt text.")
    @PutMapping(value = "/{id}/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AdminCategoryResponse setCategoryImage(@PathVariable Long id, @RequestPart("file") MultipartFile file)
            throws IOException {
        return adminCategoryService.setImage(id, file.getBytes());
    }

    @Operation(summary = "Remove the category's image")
    @DeleteMapping("/{id}/image")
    public AdminCategoryResponse removeCategoryImage(@PathVariable Long id) {
        return adminCategoryService.removeImage(id);
    }
}
