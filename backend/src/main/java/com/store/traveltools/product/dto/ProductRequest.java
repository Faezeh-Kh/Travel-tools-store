package com.store.traveltools.product.dto;

import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.store.traveltools.common.Slugs;

// The editable fields of a product, for creating one and for replacing them (PUT). name, slug and shortDescription
// are limited by their column sizes; description (a TEXT column) and the specifications are limited to keep requests
// and product pages a sensible size. The slug is the product's storefront address (/products/<slug>), so changing it
// breaks existing links. Activation has its own endpoint, and the images will come from an upload.
public record ProductRequest(
        @NotNull Long categoryId,
        @NotBlank @Size(max = 200) String name,
        @NotBlank @Size(max = 220) @Pattern(regexp = Slugs.PATTERN, message = Slugs.MESSAGE) String slug,
        @NotBlank @Size(max = 300) String shortDescription,
        @NotBlank @Size(max = 5000) String description,
        @Size(max = 50)
        Map<@NotBlank @Size(max = 100) @Pattern(regexp = KeyValueEntries.KEY_PATTERN,
                message = KeyValueEntries.KEY_MESSAGE) String,
                @NotBlank @Size(max = 500) String> specifications) {

    // Normalized before validation (Jackson builds the record first). Missing specifications mean none.
    public ProductRequest {
        name = strip(name);
        slug = Slugs.normalize(slug);
        shortDescription = strip(shortDescription);
        description = strip(description);
        specifications = KeyValueEntries.trimValues(specifications);
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }
}
