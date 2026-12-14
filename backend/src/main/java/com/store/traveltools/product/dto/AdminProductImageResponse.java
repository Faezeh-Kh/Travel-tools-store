package com.store.traveltools.product.dto;

// A product image as admins see it: file is the stored name that removing or reordering refers to.
public record AdminProductImageResponse(String file, String url, String alt) {
}
