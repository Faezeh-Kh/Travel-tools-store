package com.store.traveltools.category;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface CategoryRepository extends JpaRepository<Category, Long> {

    List<Category> findByActiveTrueOrderByNameAsc();

    List<Category> findAllByOrderByNameAsc();

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);

    boolean existsBySlug(String slug);

    boolean existsBySlugAndIdNot(String slug, Long id);

    // SELECT ... FOR UPDATE. Taken by every admin change of a category (AdminCategoryService), and by deactivation
    // so that "has no active products" stays true until it commits; activating a product must take the same lock
    // (see PROJECT.md).
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Category c where c.id = :id")
    Optional<Category> lockById(Long id);

    // Native SQL, so the category package doesn't depend on the product package's entity.
    @Query(value = "SELECT EXISTS (SELECT 1 FROM products WHERE category_id = :id AND active)", nativeQuery = true)
    boolean hasActiveProducts(Long id);
}
