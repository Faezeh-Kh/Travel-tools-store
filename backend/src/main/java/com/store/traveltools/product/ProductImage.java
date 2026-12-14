package com.store.traveltools.product;

// One entry of a product's images (the products.images JSON array): the stored file's name (ImageStorage) and an
// optional alternative text. The array's order is the display order; the first image is the product's main one.
public record ProductImage(String file, String alt) {
}
