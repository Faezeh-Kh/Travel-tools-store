package com.store.traveltools.category.dto;

import java.util.Locale;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// The editable fields of a category, for creating one and for replacing them (PUT). The limits are the column
// sizes. The slug is the category's address in the storefront (?category=<slug>), so changing it breaks existing
// links to the category. Activation has its own endpoint, and the image will come from an upload.
public record CategoryRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Size(max = 120)
        @Pattern(regexp = SLUG_PATTERN,
                message = "Slug must be lowercase letters and digits, in words separated by single hyphens.")
        String slug,
        @NotBlank @Size(max = 500) String description) {

    public static final String SLUG_PATTERN = "^[a-z0-9]+(-[a-z0-9]+)*$";

    // Normalized before validation (Jackson builds the record first).
    public CategoryRequest {
        name = name == null ? null : name.strip();
        slug = slug == null ? null : slug.strip().toLowerCase(Locale.ROOT);
        description = description == null ? null : description.strip();
    }
}
