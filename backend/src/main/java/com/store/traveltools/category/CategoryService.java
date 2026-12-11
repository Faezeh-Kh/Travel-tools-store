package com.store.traveltools.category;

import java.util.List;

import org.springframework.stereotype.Service;

import com.store.traveltools.category.dto.CategoryResponse;
import com.store.traveltools.media.MediaUrls;

@Service
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final MediaUrls mediaUrls;

    public CategoryService(CategoryRepository categoryRepository, MediaUrls mediaUrls) {
        this.categoryRepository = categoryRepository;
        this.mediaUrls = mediaUrls;
    }

    public List<CategoryResponse> getActiveCategories() {
        return categoryRepository.findByActiveTrueOrderByNameAsc().stream()
                .map(category -> new CategoryResponse(
                        category.getId(),
                        category.getName(),
                        category.getSlug(),
                        category.getDescription(),
                        mediaUrls.url(category.getImageFile())))
                .toList();
    }
}
