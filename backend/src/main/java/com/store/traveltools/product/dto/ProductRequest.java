package com.store.traveltools.product.dto;

import java.util.LinkedHashMap;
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
        Map<@NotBlank @Size(max = 100) @Pattern(regexp = SPECIFICATION_KEY_PATTERN,
                message = "Must not start or end with whitespace.") String,
                @NotBlank @Size(max = 500) String> specifications) {

    // No whitespace at either end. Keys are checked rather than trimmed: trimming could turn two keys into the same
    // one (" weight" and "weight") and silently drop one of the values.
    public static final String SPECIFICATION_KEY_PATTERN = "^(?s)\\S(.*\\S)?$";

    // Normalized before validation (Jackson builds the record first). Missing specifications mean none.
    public ProductRequest {
        name = strip(name);
        slug = Slugs.normalize(slug);
        shortDescription = strip(shortDescription);
        description = strip(description);
        Map<String, String> normalized = new LinkedHashMap<>();
        if (specifications != null) {
            specifications.forEach((key, value) -> normalized.put(key, strip(value)));
        }
        specifications = normalized;
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }
}
