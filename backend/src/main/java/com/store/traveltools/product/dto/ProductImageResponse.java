package com.store.traveltools.product.dto;

// A product image as the storefront shows it. alt is null when the admin gave none; the product's name stands in.
public record ProductImageResponse(String url, String alt) {
}
