package com.store.traveltools.product;

import java.io.IOException;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.store.traveltools.common.OpenApiConfig;
import com.store.traveltools.product.dto.AdminProductImageResponse;
import com.store.traveltools.product.dto.ProductImagesRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

// Admin-only (SecurityConfig protects /api/admin/**). Every endpoint answers with the product's images after the
// change, in order; the first is the main image.
@RestController
@RequestMapping("/api/admin/products/{productId}/images")
@SecurityRequirement(name = OpenApiConfig.ADMIN_SESSION)
public class AdminProductImageController {

    private final AdminProductImageService adminProductImageService;

    public AdminProductImageController(AdminProductImageService adminProductImageService) {
        this.adminProductImageService = adminProductImageService;
    }

    @Operation(summary = "Upload an image and add it after the product's other images",
            description = "multipart/form-data with the image in \"file\" and an optional \"alt\" text (at most 250 "
                    + "characters). JPEG, PNG or WebP (not animated), at most 5 MB and 4096 x 4096 pixels: a larger file is a "
                    + "413, another format a 415, an empty, damaged or oversized image a 400. A product has at most "
                    + "8 images (409).")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public List<AdminProductImageResponse> addImage(@PathVariable Long productId,
            @RequestPart("file") MultipartFile file, @RequestParam(value = "alt", required = false) String alt)
            throws IOException {
        return adminProductImageService.addImage(productId, file.getBytes(), alt);
    }

    @Operation(summary = "Remove one of the product's images",
            description = "The file stays available, since orders placed earlier may show it.")
    @DeleteMapping("/{file}")
    public List<AdminProductImageResponse> removeImage(@PathVariable Long productId, @PathVariable String file) {
        return adminProductImageService.removeImage(productId, file);
    }

    @Operation(summary = "Set the order and alt texts of the product's images",
            description = "Lists exactly the product's current images, each once; the first becomes the main "
                    + "image. A list that no longer matches the product's images (one was added or removed "
                    + "meanwhile) is a 409.")
    @PutMapping
    public List<AdminProductImageResponse> replaceImages(@PathVariable Long productId,
            @Valid @RequestBody ProductImagesRequest request) {
        return adminProductImageService.replaceImages(productId, request);
    }
}
