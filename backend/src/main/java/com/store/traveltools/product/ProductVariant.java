package com.store.traveltools.product;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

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
@Table(name = "product_variants")
public class ProductVariant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(nullable = false, unique = true)
    private String sku;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, String> attributes;

    @Column(nullable = false)
    private BigDecimal price;

    @Column(name = "stock_quantity", nullable = false)
    private Integer stockQuantity;

    @Column(nullable = false)
    private boolean active;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ProductVariant() {
    }

    // Package-private: created by AdminVariantService, and by tests in this package for fixture rows.
    ProductVariant(Product product, String sku, Map<String, String> attributes, BigDecimal price,
            Integer stockQuantity, boolean active) {
        this.product = product;
        this.sku = sku;
        this.attributes = attributes;
        this.price = price;
        this.stockQuantity = stockQuantity;
        this.active = active;
    }

    // The text an order stores for this variant (order_items.variant_description, VARCHAR(500)), e.g.
    // {"رنگ": "سبز", "ظرفیت": "۴۰ لیتر"} -> "رنگ: سبز، ظرفیت: ۴۰ لیتر". A variant without attributes (a product's
    // single default variant) gets an empty description. Admin changes keep it within the column
    // (AdminVariantService), so checkout can always store it.
    public static String describe(Map<String, String> attributes) {
        return attributes.entrySet().stream()
                .map(entry -> entry.getKey() + ": " + entry.getValue())
                .collect(Collectors.joining("، "));
    }

    // The fields an admin edits together. Stock and status have their own operations.
    void update(String sku, Map<String, String> attributes, BigDecimal price) {
        this.sku = sku;
        this.attributes = attributes;
        this.price = price;
    }

    // The value an admin counted; AdminVariantService holds the row lock and checks the value the admin saw, so a
    // checkout's reduction is never written over unnoticed. Like decreaseStock, it keeps stock non-negative even if
    // a caller skips the request validation.
    void setStockQuantity(int stockQuantity) {
        if (stockQuantity < 0) {
            throw new IllegalArgumentException("Stock can't be negative: " + stockQuantity);
        }
        this.stockQuantity = stockQuantity;
    }

    void setActive(boolean active) {
        this.active = active;
    }

    // Called when a cancelled order returns its units (AdminOrderService, which has locked this row). Works for an
    // inactive variant too: the units are on the shelf again either way.
    public void increaseStock(int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException("Quantity must be positive: " + quantity);
        }
        stockQuantity = Math.addExact(stockQuantity, quantity);
    }

    // Called by checkout, which has already locked this row and checked stock (throwing a 409 when it is
    // short); this guard keeps the invariant even if a caller skips that check.
    public void decreaseStock(int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException("Quantity must be positive: " + quantity);
        }
        if (quantity > stockQuantity) {
            throw new IllegalArgumentException(
                    "Cannot remove %d unit(s) of %s; only %d in stock.".formatted(quantity, sku, stockQuantity));
        }
        stockQuantity -= quantity;
    }

    public Long getId() {
        return id;
    }

    public Product getProduct() {
        return product;
    }

    public String getSku() {
        return sku;
    }

    public Map<String, String> getAttributes() {
        return attributes;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public Integer getStockQuantity() {
        return stockQuantity;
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
