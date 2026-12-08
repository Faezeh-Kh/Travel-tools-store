package com.store.traveltools.product.dto;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// The fields of a variant an admin edits together (PUT). Stock and status have their own endpoints: a form loaded
// a while ago would otherwise write back an old stock value and undo the sales made since.
//
// The SKU fits its column and looks like the existing ones (e.g. TENT-3P-GRN). The price fits NUMERIC(10, 2) and is
// above zero - a zero price is far more likely a mistake than a free item. The attributes follow the specification
// rules; their combined text must also fit an order's variant description (AdminVariantService checks that).
public record VariantRequest(
        @NotBlank @Size(max = 64) @Pattern(regexp = SKU_PATTERN, message = SKU_MESSAGE) String sku,
        @Size(max = 20)
        Map<@NotBlank @Size(max = 100) @Pattern(regexp = KeyValueEntries.KEY_PATTERN,
                message = KeyValueEntries.KEY_MESSAGE) String,
                @NotBlank @Size(max = 500) String> attributes,
        @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 8, fraction = 2) BigDecimal price) {

    public static final String SKU_PATTERN = "^[A-Z0-9]+(-[A-Z0-9]+)*$";
    public static final String SKU_MESSAGE =
            "SKU must be uppercase letters and digits, in words separated by single hyphens.";

    // Normalized before validation (Jackson builds the record first). Missing attributes mean none.
    public VariantRequest {
        sku = normalizeSku(sku);
        attributes = KeyValueEntries.trimValues(attributes);
    }

    static String normalizeSku(String sku) {
        return sku == null ? null : sku.strip().toUpperCase(Locale.ROOT);
    }
}
