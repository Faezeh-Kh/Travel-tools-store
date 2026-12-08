package com.store.traveltools.product.dto;

import java.math.BigDecimal;
import java.util.Map;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

// A new variant: the VariantRequest fields (same rules) plus its starting stock. New variants start active.
public record CreateVariantRequest(
        @NotBlank @Size(max = 64)
        @Pattern(regexp = VariantRequest.SKU_PATTERN, message = VariantRequest.SKU_MESSAGE) String sku,
        @Size(max = 20)
        Map<@NotBlank @Size(max = 100) @Pattern(regexp = KeyValueEntries.KEY_PATTERN,
                message = KeyValueEntries.KEY_MESSAGE) String,
                @NotBlank @Size(max = 500) String> attributes,
        @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 8, fraction = 2) BigDecimal price,
        @NotNull @PositiveOrZero Integer stockQuantity) {

    public CreateVariantRequest {
        sku = VariantRequest.normalizeSku(sku);
        attributes = KeyValueEntries.trimValues(attributes);
    }

    public VariantRequest fields() {
        return new VariantRequest(sku, attributes, price);
    }
}
