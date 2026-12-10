package com.store.traveltools.order.dto;

import java.math.BigDecimal;

// An order line as admins see it: the purchase-time snapshot, plus the ids of the product and variant it came
// from (which may have changed or been deactivated since).
public record AdminOrderItemResponse(Long productId, Long productVariantId, String productName,
        String variantDescription, String productImage, String sku, Integer quantity, BigDecimal unitPrice,
        BigDecimal totalPrice) {
}
