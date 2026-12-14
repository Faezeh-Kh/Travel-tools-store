package com.store.traveltools.product;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import com.store.traveltools.category.Category;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "products")
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, unique = true)
    private String slug;

    @Column(name = "short_description", nullable = false)
    private String shortDescription;

    @Column(nullable = false)
    private String description;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<ProductImage> images;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, String> specifications;

    @Column(nullable = false)
    private boolean active;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Product() {
    }

    // Package-private: created by AdminProductService, and by tests in this package for fixture rows.
    Product(Category category, String name, String slug, String shortDescription, String description,
            List<ProductImage> images, Map<String, String> specifications, boolean active) {
        this.category = category;
        this.name = name;
        this.slug = slug;
        this.shortDescription = shortDescription;
        this.description = description;
        this.images = images;
        this.specifications = specifications;
        this.active = active;
    }

    // The images are not edited here: AdminProductImageService changes them (uploads, removals, order, alt text).
    void update(Category category, String name, String slug, String shortDescription, String description,
            Map<String, String> specifications) {
        this.category = category;
        this.name = name;
        this.slug = slug;
        this.shortDescription = shortDescription;
        this.description = description;
        this.specifications = specifications;
    }

    // AdminProductService decides whether a change is allowed and takes the locks it needs.
    void setActive(boolean active) {
        this.active = active;
    }

    // A new list rather than changes to the loaded one: AdminProductImageService builds it under the product lock.
    void setImages(List<ProductImage> images) {
        this.images = List.copyOf(images);
    }

    public Long getId() {
        return id;
    }

    public Category getCategory() {
        return category;
    }

    public String getName() {
        return name;
    }

    public String getSlug() {
        return slug;
    }

    public String getShortDescription() {
        return shortDescription;
    }

    public String getDescription() {
        return description;
    }

    public List<ProductImage> getImages() {
        return images;
    }

    // The main image's file name, or null for a product without images. The catalog query (ProductRepository)
    // follows the same "first image" rule in SQL.
    public String getPrimaryImageFile() {
        return images.isEmpty() ? null : images.get(0).file();
    }

    public Map<String, String> getSpecifications() {
        return specifications;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
