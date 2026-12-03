package com.store.traveltools.category.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.store.traveltools.common.Slugs;

// The editable fields of a category, for creating one and for replacing them (PUT). The limits are the column
// sizes. The slug is the category's address in the storefront (?category=<slug>), so changing it breaks existing
// links to the category. Activation has its own endpoint, and the image will come from an upload.
public record CategoryRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Size(max = 120) @Pattern(regexp = Slugs.PATTERN, message = Slugs.MESSAGE) String slug,
        @NotBlank @Size(max = 500) String description) {

    // Normalized before validation (Jackson builds the record first).
    public CategoryRequest {
        name = name == null ? null : name.strip();
        slug = Slugs.normalize(slug);
        description = description == null ? null : description.strip();
    }
}
