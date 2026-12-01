package com.shoptriva.catalog.service;

import com.shoptriva.catalog.dto.*;
import com.shoptriva.catalog.entity.Category;
import com.shoptriva.catalog.mapper.CategoryMapper;
import com.shoptriva.catalog.repository.CategoryRepository;
import com.shoptriva.common.cache.CacheNames;
import com.shoptriva.common.cache.CatalogCacheInvalidationEvent;
import com.shoptriva.common.exception.CategoryNotFoundException;
import com.shoptriva.common.exception.DuplicateCategoryException;

import lombok.RequiredArgsConstructor;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class CategoryServiceImpl implements CategoryService {

    private final CategoryRepository categoryRepository;
    private final ApplicationEventPublisher eventPublisher;

    // ==========================================
    // 1. CREATE CATEGORY
    // ==========================================

    @Override
    @Transactional
    public CategoryResponse createCategory(
            CategoryRequest request
    ) {

        if (categoryRepository.existsByName(
                request.getName()
        )) {

            throw new DuplicateCategoryException(
                    request.getName()
            );
        }

        Category category =
                CategoryMapper.toEntity(request);

        Category saved =
                categoryRepository.save(category);

        CategoryResponse response =
                CategoryMapper.toResponse(saved);

        eventPublisher.publishEvent(
                new CatalogCacheInvalidationEvent(
                        CacheNames.CATEGORY_LIST,
                        "all"
                )
        );

        return response;
    }

    // ==========================================
    // 2. GET ALL CATEGORIES
    // ==========================================

    @Override
    @Cacheable(
            cacheNames = CacheNames.CATEGORY_LIST,
            key = "'all'"
    )
    @Transactional(readOnly = true)
    public List<CategoryResponse> getAllCategories() {

        return categoryRepository
                .findAll()
                .stream()
                .map(CategoryMapper::toResponse)
                .toList();
    }

    // ==========================================
    // 3. GET CATEGORY BY ID
    // ==========================================

    @Override
    @Cacheable(
            cacheNames = CacheNames.CATEGORIES,
            key = "#id"
    )
    @Transactional(readOnly = true)
    public CategoryResponse getCategoryById(Long id) {

        Category category = categoryRepository
                .findById(id)
                .orElseThrow(() ->
                        new CategoryNotFoundException(id)
                );

        return CategoryMapper.toResponse(category);
    }
}
