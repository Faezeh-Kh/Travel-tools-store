package com.store.traveltools.category;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "categories")
public class Category {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String name;

    @Column(nullable = false, unique = true)
    private String slug;

    @Column(nullable = false)
    private String description;

    // The stored image's file name (ImageStorage), or null. MediaUrls makes the URL.
    @Column(name = "image_file", nullable = true)
    private String imageFile;

    @Column(nullable = false)
    private boolean active;

    protected Category() {
    }

    // Package-private: created by AdminCategoryService, and by tests in this package for fixture rows.
    Category(String name, String slug, String description, String imageFile, boolean active) {
        this.name = name;
        this.slug = slug;
        this.description = description;
        this.imageFile = imageFile;
        this.active = active;
    }

    // The image is not edited here: AdminCategoryService sets it from an upload.
    void update(String name, String slug, String description) {
        this.name = name;
        this.slug = slug;
        this.description = description;
    }

    // AdminCategoryService decides whether a change is allowed (no deactivation while products are active).
    void setActive(boolean active) {
        this.active = active;
    }

    void setImageFile(String imageFile) {
        this.imageFile = imageFile;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getSlug() {
        return slug;
    }

    public String getDescription() {
        return description;
    }

    public String getImageFile() {
        return imageFile;
    }

    public boolean isActive() {
        return active;
    }
}
