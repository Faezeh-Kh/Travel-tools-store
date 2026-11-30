package com.store.traveltools.category;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.store.traveltools.category.dto.AdminCategoryResponse;
import com.store.traveltools.category.dto.CategoryRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;

// Category management for admins. Categories are never deleted (products reference them); they are deactivated,
// which hides them from the storefront's category list. A category can only be deactivated once none of its
// products is active, so that no product on sale sits in a hidden category.
//
// Edits and status changes of the same category take its row lock, so they run one after the other and none of
// them writes back fields it read before another one committed. Two edits of the same fields: the last one wins.
@Service
@Transactional(readOnly = true)
public class AdminCategoryService {

    private final CategoryRepository categoryRepository;

    public AdminCategoryService(CategoryRepository categoryRepository) {
        this.categoryRepository = categoryRepository;
    }

    // Not paginated: a store has a few dozen categories at most.
    public List<AdminCategoryResponse> listCategories() {
        return categoryRepository.findAllByOrderByNameAsc().stream().map(AdminCategoryService::toResponse).toList();
    }

    public AdminCategoryResponse getCategory(Long id) {
        return toResponse(find(id));
    }

    // New categories start active. The existence checks give a clear 409 in the normal case; the unique
    // constraints still decide if two requests use the same name or slug at the same moment (409 as well).
    @Transactional
    public AdminCategoryResponse createCategory(CategoryRequest request) {
        if (categoryRepository.existsByName(request.name())) {
            throw nameTaken(request.name());
        }
        if (categoryRepository.existsBySlug(request.slug())) {
            throw slugTaken(request.slug());
        }
        Category category = new Category(request.name(), request.slug(), request.description(), null, true);
        return toResponse(categoryRepository.save(category));
    }

    // Under the row lock, like setActive: Hibernate's UPDATE writes every column, so an edit that read the row
    // before a concurrent deactivation committed would write active = true back. With the lock, the second of the
    // two waits and reads the first one's result.
    @Transactional
    public AdminCategoryResponse updateCategory(Long id, CategoryRequest request) {
        Category category = categoryRepository.lockById(id).orElseThrow(() -> notFound(id));
        if (categoryRepository.existsByNameAndIdNot(request.name(), id)) {
            throw nameTaken(request.name());
        }
        if (categoryRepository.existsBySlugAndIdNot(request.slug(), id)) {
            throw slugTaken(request.slug());
        }
        category.update(request.name(), request.slug(), request.description());
        return toResponse(category);
    }

    // Under the category's row lock, so the "no active products" check still holds when the change commits.
    @Transactional
    public AdminCategoryResponse setActive(Long id, boolean active) {
        Category category = categoryRepository.lockById(id).orElseThrow(() -> notFound(id));
        if (!active && category.isActive() && categoryRepository.hasActiveProducts(id)) {
            throw new ConflictException("Deactivate or move this category's active products first.");
        }
        category.setActive(active);
        return toResponse(category);
    }

    private Category find(Long id) {
        return categoryRepository.findById(id).orElseThrow(() -> notFound(id));
    }

    private static ConflictException nameTaken(String name) {
        return new ConflictException("A category named %s already exists.".formatted(name));
    }

    private static ConflictException slugTaken(String slug) {
        return new ConflictException("Another category already uses the slug %s.".formatted(slug));
    }

    private static NotFoundException notFound(Long id) {
        return new NotFoundException("Category not found: " + id);
    }

    private static AdminCategoryResponse toResponse(Category category) {
        return new AdminCategoryResponse(category.getId(), category.getName(), category.getSlug(),
                category.getDescription(), category.getImageUrl(), category.isActive());
    }
}
