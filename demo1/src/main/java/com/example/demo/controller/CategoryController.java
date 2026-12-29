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
import com.example.demo.web.RequestUtils;

/**
 * 商品分类：前台读取（公开），管理端增删改查（/api/admin/categories，由拦截器要求 admin）。
 */
@RestController
@RequestMapping("/api")
public class CategoryController {

    private static final int MAX_NAME = 20;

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
        categoryMapper.lockAllIds();
        String name = RequestUtils.textOf(body, "name");
        String emoji = RequestUtils.textOf(body, "emoji");
        Integer sortOrder = RequestUtils.intOf(body, "sortOrder");

        String invalid = validateName(name);
        if (invalid != null) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(invalid));
        }
        if (categoryMapper.countByName(name) > 0) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("分类「" + name + "」已存在"));
        }

        Category category = new Category();
        category.setName(name);
        category.setEmoji(emoji.isEmpty() ? "📦" : emoji);
        category.setSortOrder(sortOrder == null ? 0 : sortOrder);
        category.setCreatedAt(LocalDateTime.now());
        categoryMapper.insert(category);

        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("categoryId", category.getId());
        return ResponseEntity.ok(ApiResponses.ok("分类已新增", extras));
    }

    @PutMapping("/admin/categories/{id}")
    @Transactional
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        categoryMapper.lockAllIds();
        Category category = categoryMapper.findById(id);
        if (category == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("分类不存在"));
        }
        String newName = RequestUtils.textOf(body, "name");
        String emoji = RequestUtils.textOf(body, "emoji");
        Integer sortOrder = RequestUtils.intOf(body, "sortOrder");

        String invalid = validateName(newName);
        if (invalid != null) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(invalid));
        }
        if (categoryMapper.countByNameExcludingId(newName, id) > 0) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("分类「" + newName + "」已存在"));
        }

        String oldName = category.getName();
        // FK ON UPDATE CASCADE preserves references atomically.
        category.setName(newName);
        category.setEmoji(emoji.isEmpty() ? "📦" : emoji);
        if (sortOrder != null) {
            category.setSortOrder(sortOrder);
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

    private String validateName(String name) {
        if (name == null || name.isBlank()) {
            return "请填写分类名称";
        }
        if (name.length() > MAX_NAME) {
            return "分类名称不能超过 " + MAX_NAME + " 字";
        }
        return null;
    }
}
