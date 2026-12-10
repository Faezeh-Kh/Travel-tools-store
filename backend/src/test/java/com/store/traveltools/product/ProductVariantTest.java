package com.store.traveltools.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProductVariantTest {

    // Admins replace the stock through AdminVariantService; the entity still refuses a negative value, like
    // decreaseStock does, in case a caller skips the request validation.
    @Test
    void setStockQuantity_acceptsZeroAndMore_andRejectsNegativeValues() {
        ProductVariant variant = variantWithStock(5);

        variant.setStockQuantity(0);
        assertThat(variant.getStockQuantity()).isZero();
        variant.setStockQuantity(12);
        assertThat(variant.getStockQuantity()).isEqualTo(12);

        assertThatThrownBy(() -> variant.setStockQuantity(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(variant.getStockQuantity()).isEqualTo(12);
    }

    @Test
    void describe_joinsAttributesInOrder_andIsEmptyWithoutAttributes() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("رنگ", "سبز");
        attributes.put("سایز", "L");

        assertThat(ProductVariant.describe(attributes)).isEqualTo("رنگ: سبز، سایز: L");
        assertThat(ProductVariant.describe(Map.of())).isEmpty();
    }

    private static ProductVariant variantWithStock(int stock) {
        return new ProductVariant(null, "SKU-1", Map.of(), new BigDecimal("100.00"), stock, true);
    }

    // A cancelled order's units come back (AdminOrderService). A stock beyond the int range fails loudly rather
    // than wrapping around to a negative number.
    @Test
    void increaseStock_addsTheQuantity_andRejectsNonPositiveQuantitiesAndOverflow() {
        ProductVariant variant = variantWithStock(3);

        variant.increaseStock(2);
        assertThat(variant.getStockQuantity()).isEqualTo(5);

        assertThatThrownBy(() -> variant.increaseStock(0)).isInstanceOf(IllegalArgumentException.class);
        ProductVariant full = variantWithStock(Integer.MAX_VALUE - 1);
        assertThatThrownBy(() -> full.increaseStock(2)).isInstanceOf(ArithmeticException.class);
        assertThat(full.getStockQuantity()).isEqualTo(Integer.MAX_VALUE - 1);
    }

    @Test
    void decreaseStock_subtractsTheQuantity() {
        ProductVariant variant = variantWithStock(10);

        variant.decreaseStock(3);

        assertThat(variant.getStockQuantity()).isEqualTo(7);
    }

    @Test
    void decreaseStock_canTakeTheLastUnits() {
        ProductVariant variant = variantWithStock(3);

        variant.decreaseStock(3);

        assertThat(variant.getStockQuantity()).isZero();
    }

    @Test
    void decreaseStock_refusesToGoBelowZero() {
        ProductVariant variant = variantWithStock(2);

        assertThatThrownBy(() -> variant.decreaseStock(3)).isInstanceOf(IllegalArgumentException.class);
        assertThat(variant.getStockQuantity()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void decreaseStock_rejectsNonPositiveQuantity(int quantity) {
        ProductVariant variant = variantWithStock(5);

        assertThatThrownBy(() -> variant.decreaseStock(quantity)).isInstanceOf(IllegalArgumentException.class);
        assertThat(variant.getStockQuantity()).isEqualTo(5);
    }
}
