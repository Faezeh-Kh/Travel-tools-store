package com.store.traveltools.product;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface ProductVariantRepository extends JpaRepository<ProductVariant, Long> {

    List<ProductVariant> findByProductIdAndActiveTrueOrderByIdAsc(Long productId);

    List<ProductVariant> findByProductIdOrderByIdAsc(Long productId);

    boolean existsBySku(String sku);

    boolean existsBySkuAndIdNot(String sku, Long id);

    // SELECT ... FOR UPDATE on one variant, taken by every admin change of it (AdminVariantService). Checkout locks
    // the same rows, so an admin change waits for a running checkout and the next checkout sees the change.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from ProductVariant v where v.id = :id")
    Optional<ProductVariant> lockById(Long id);

    // SELECT ... FOR UPDATE on all of a product's variants, sorted by id like checkout's lockAllByIdOrderById, so
    // the two take overlapping locks in the same order. Used by product deactivation to wait for running checkouts.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from ProductVariant v where v.product.id = :productId order by v.id")
    List<ProductVariant> lockAllByProductIdOrderById(Long productId);

    Optional<ProductVariant> findByIdAndActiveTrue(Long id);

    // SELECT ... FOR UPDATE on every requested variant, used by checkout so that two checkouts touching
    // the same variant are serialized and the second one reads the stock the first one left behind.
    // Ordering by id makes every transaction acquire overlapping locks in the same order, which is what
    // prevents two checkouts from deadlocking on each other.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from ProductVariant v where v.id in :ids order by v.id")
    List<ProductVariant> lockAllByIdOrderById(Collection<Long> ids);
}
