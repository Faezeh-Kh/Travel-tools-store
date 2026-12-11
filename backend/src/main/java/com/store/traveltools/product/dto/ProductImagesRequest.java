package com.store.traveltools.product.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

// The product's images in their new order, with their alt texts: exactly the images the product has, each once.
// The first one becomes the main image.
public record ProductImagesRequest(@NotNull @Valid List<@NotNull Image> images) {

    public record Image(@NotBlank String file, String alt) {
    }
}
