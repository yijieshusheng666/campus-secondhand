package com.example.demo.controller;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.demo.entity.Category;
import com.example.demo.mapper.CategoryMapper;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.web.ApiResponses;
import com.example.demo.web.CategoryInput;

/**
 * 商品分类：前台读取（公开），管理端增删改查（/api/admin/categories，由拦截器要求 admin）。
 */
@RestController
@RequestMapping("/api")
public class CategoryController {

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private GoodsMapper goodsMapper;
    @Autowired private com.example.demo.service.GoodsIndexSync index;

    // 前台：首页分类胶囊 / 发布页下拉框都从这里读取，不再写死在前端
    @GetMapping("/categories")
    public List<Category> list() {
        return categoryMapper.findAll();
    }

    @PostMapping("/admin/categories")
    @Transactional
    public ResponseEntity<?> create(@RequestBody Map<String, Object> body) {
        CategoryInput input;
        try { input = CategoryInput.parse(body); }
        catch (IllegalArgumentException invalid) { return ResponseEntity.badRequest().body(ApiResponses.fail(invalid.getMessage())); }
        categoryMapper.lockAllIds();
        String name = input.name();
        if (categoryMapper.countByName(name) > 0) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("分类「" + name + "」已存在"));
        }

        Category category = new Category();
        category.setName(name);
        category.setEmoji(input.emoji());
        category.setSortOrder(input.sortOrder() == null ? 0 : input.sortOrder());
        category.setCreatedAt(LocalDateTime.now());
        categoryMapper.insert(category);

        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("categoryId", category.getId());
        return ResponseEntity.ok(ApiResponses.ok("分类已新增", extras));
    }

    @PutMapping("/admin/categories/{id}")
    @Transactional
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        CategoryInput input;
        try { input = CategoryInput.parse(body); }
        catch (IllegalArgumentException invalid) { return ResponseEntity.badRequest().body(ApiResponses.fail(invalid.getMessage())); }
        categoryMapper.lockAllIds();
        Category category = categoryMapper.findById(id);
        if (category == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("分类不存在"));
        }
        String newName = input.name();
        if (categoryMapper.countByNameExcludingId(newName, id) > 0) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("分类「" + newName + "」已存在"));
        }

        String oldName = category.getName();
        // FK ON UPDATE CASCADE preserves references atomically.
        category.setName(newName);
        category.setEmoji(input.emoji());
        if (input.sortOrder() != null) {
            category.setSortOrder(input.sortOrder());
        }
        categoryMapper.update(category);
        if(!oldName.equals(newName))index.enqueueCategory(newName);
        return ResponseEntity.ok(ApiResponses.ok("分类已更新"));
    }

    @DeleteMapping("/admin/categories/{id}")
    @Transactional
    public ResponseEntity<?> delete(@PathVariable Long id) {
        categoryMapper.lockAllIds();
        Category category = categoryMapper.findById(id);
        if (category == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("分类不存在"));
        }
        int goodsCount = categoryMapper.countGoodsByCategory(category.getName());
        if (goodsCount > 0) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "该分类下还有 " + goodsCount + " 件商品，不能删除"));
        }
        if(categoryMapper.countWantedByCategory(category.getName())>0)return ResponseEntity.badRequest().body(ApiResponses.fail("该分类仍有求购记录，不能删除"));
        if (categoryMapper.countAll() <= 1) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("至少保留一个商品分类"));
        }
        categoryMapper.deleteById(id);
        return ResponseEntity.ok(ApiResponses.ok("分类已删除"));
    }

}
