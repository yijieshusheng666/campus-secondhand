package com.example.demo.controller;

import java.io.File;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.alibaba.fastjson2.JSONObject;
import com.example.demo.auth.AuthContext;
import com.example.demo.entity.Category;
import com.example.demo.entity.Goods;
import com.example.demo.entity.GoodsImage;
import com.example.demo.mapper.CategoryMapper;
import com.example.demo.mapper.GoodsImageMapper;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.service.AiClient;
import com.example.demo.web.ApiResponses;
import com.example.demo.web.RequestUtils;
import com.example.demo.web.UploadPaths;

/**
 * 商品模块：浏览 / 详情 / 我的商品 / 发布 / 编辑 / 上下架。
 *
 * <p>状态规则：发布或编辑后进入「待审核」，由管理端审核通过后才变成「在售」；
 * 作者可以把「在售」商品下架为「已下架」，也可以把「已下架」商品重新上架。</p>
 */
@RestController
@RequestMapping("/api/goods")
public class GoodsController {

    private static final Logger logger = LoggerFactory.getLogger(GoodsController.class);

    private static final int MAX_TITLE = 80;
    private static final int MAX_DESCRIPTION = 1000;
    private static final int MAX_COURSE_CODE = 40;

    /**
     * 允许上传的图片扩展名白名单。
     * 落盘文件名只可能是 {@code UUID.已知后缀}，避免同源存储型 XSS 与路径穿越。
     */
    private static final Set<String> ALLOWED_IMAGE_EXT =
            Set.of("jpg", "jpeg", "png", "webp", "gif");

    @Autowired
    private GoodsMapper goodsMapper;

    @Autowired
    private GoodsImageMapper goodsImageMapper;

    @Autowired
    private CategoryMapper categoryMapper;

    @Autowired
    private AiClient aiClient;

    // 前台商品列表：只返回「在售」，支持分类、关键词（标题/分类/描述/课程号）
    @GetMapping
    public List<Goods> list(@RequestParam(required = false) String category,
                            @RequestParam(required = false) String keyword) {
        return goodsMapper.findAvailable(category, keyword);
    }

    // 我发布的商品：包含全部状态，供个人中心管理（待审核 / 在售 / 已下架 / 已售 / 未通过）
    @GetMapping("/mine")
    public List<Goods> mine() {
        return goodsMapper.findByUserId(AuthContext.requireUserId());
    }

    // 商品详情：订单、消息、个人中心都靠 id 取，不限制状态
    @GetMapping("/{id}")
    public ResponseEntity<Goods> getById(@PathVariable Long id) {
        Goods goods = goodsMapper.findById(id);
        if (goods == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(goods);
    }

    // 发布商品（带图片上传）：进入「待审核」，管理员通过后才在首页展示
    @PostMapping
    @Transactional
    public ResponseEntity<Map<String, Object>> create(
            @RequestParam String title,
            @RequestParam String category,
            @RequestParam BigDecimal price,
            @RequestParam String description,
            @RequestParam(value = "courseCode", required = false) String courseCode,
            @RequestParam(value = "images", required = false) MultipartFile[] images) {
        try {
            Long userId = AuthContext.requireUserId();
            String cleanTitle = title == null ? "" : title.trim();
            String cleanCategory = category == null ? "" : category.trim();
            String cleanDesc = description == null ? "" : description.trim();
            String cleanCourse = courseCode == null ? "" : courseCode.trim();

            String invalid = validateFields(cleanTitle, cleanCategory, price, cleanDesc, cleanCourse);
            if (invalid != null) {
                return ResponseEntity.badRequest().body(ApiResponses.fail(invalid));
            }

            // A6 内容风控：违禁内容直接拒绝发布（前端发布前也会查一次，这里是后端兜底）
            JSONObject check = aiClient.moderate(cleanTitle, cleanDesc);
            if (check != null && "block".equals(check.getString("level"))) {
                Map<String, Object> rejected = new LinkedHashMap<>();
                rejected.put("success", false);
                rejected.put("message", check.getString("message"));
                rejected.put("level", "block");
                return ResponseEntity.badRequest().body(rejected);
            }

            // 先校验图片后缀并落盘，再写数据库，避免半成品商品记录
            List<String> imageUrls = storeImages(images);

            Goods goods = new Goods();
            goods.setTitle(cleanTitle);
            goods.setCategory(cleanCategory);
            goods.setPrice(price);
            goods.setDescription(cleanDesc);
            goods.setUserId(userId);
            goods.setCourseCode(cleanCourse.isEmpty() ? null : cleanCourse);
            goods.setStatus(Goods.STATUS_PENDING);
            goods.setRejectReason(null);
            goods.setCreatedAt(LocalDateTime.now());
            goodsMapper.insert(goods);

            for (String url : imageUrls) {
                GoodsImage gi = new GoodsImage();
                gi.setGoodsId(goods.getId());
                gi.setImageUrl(url);
                goodsImageMapper.insert(gi);
            }

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("goodsId", goods.getId());
            body.put("status", Goods.STATUS_PENDING);
            body.put("message", "发布成功，等待管理员审核");
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(e.getMessage()));
        } catch (Exception e) {
            logger.warn("发布商品失败 userId={}", AuthContext.userIdOrNull(), e);
            return ResponseEntity.badRequest().body(ApiResponses.fail("发布失败，请稍后重试"));
        }
    }

    // 编辑商品：只有作者本人可以改；修改后重新进入「待审核」，需管理员再次审核
    @PutMapping("/{id}")
    @Transactional
    public ResponseEntity<Map<String, Object>> update(@PathVariable Long id,
                                                      @RequestBody Map<String, Object> body) {
        try {
            Goods goods = goodsMapper.findById(id);
            if (goods == null) {
                return ResponseEntity.status(404).body(ApiResponses.fail("商品不存在"));
            }
            Long userId = AuthContext.requireUserId();
            if (!userId.equals(goods.getUserId())) {
                return ResponseEntity.status(403).body(ApiResponses.fail("只能编辑自己发布的商品"));
            }
            if (Goods.STATUS_SOLD.equals(goods.getStatus())) {
                return ResponseEntity.badRequest().body(ApiResponses.fail("已售出的商品不能编辑"));
            }

            String title = RequestUtils.textOf(body, "title");
            String category = RequestUtils.textOf(body, "category");
            BigDecimal price = RequestUtils.decimalOf(body, "price");
            String description = RequestUtils.textOf(body, "description");
            String courseCode = RequestUtils.textOf(body, "courseCode");

            String invalid = validateFields(title, category, price, description, courseCode);
            if (invalid != null) {
                return ResponseEntity.badRequest().body(ApiResponses.fail(invalid));
            }

            JSONObject check = aiClient.moderate(title, description);
            if (check != null && "block".equals(check.getString("level"))) {
                Map<String, Object> rejected = new LinkedHashMap<>();
                rejected.put("success", false);
                rejected.put("message", check.getString("message"));
                rejected.put("level", "block");
                return ResponseEntity.badRequest().body(rejected);
            }

            goods.setTitle(title);
            goods.setCategory(category);
            goods.setPrice(price);
            goods.setDescription(description);
            goods.setCourseCode(courseCode.isEmpty() ? null : courseCode);
            // 修改后重新进入审核，防止绕过审核直接上架违规内容
            goods.setStatus(Goods.STATUS_PENDING);
            goods.setRejectReason(null);
            goodsMapper.update(goods);

            Map<String, Object> result = ApiResponses.ok("修改成功，商品需重新审核后上架");
            result.put("status", Goods.STATUS_PENDING);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.warn("编辑商品失败 id={}", id, e);
            return ResponseEntity.badRequest().body(ApiResponses.fail("编辑失败，请稍后重试"));
        }
    }

    // 下架 / 重新上架：作者本人或管理员
    @PutMapping("/{id}/status")
    @Transactional
    public ResponseEntity<Map<String, Object>> changeStatus(@PathVariable Long id,
                                                            @RequestBody Map<String, Object> body) {
        Goods goods = goodsMapper.findById(id);
        if (goods == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("商品不存在"));
        }
        Long userId = AuthContext.requireUserId();
        if (!userId.equals(goods.getUserId()) && !AuthContext.isAdmin()) {
            return ResponseEntity.status(403).body(ApiResponses.fail("只能操作自己发布的商品"));
        }

        String target = RequestUtils.textOf(body, "status");
        if (!Goods.STATUS_OFF.equals(target) && !Goods.STATUS_ON_SALE.equals(target)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("只能变更为「已下架」或「在售」"));
        }
        String current = goods.getStatus();
        if (Goods.STATUS_OFF.equals(target)) {
            if (!Goods.STATUS_ON_SALE.equals(current)) {
                return ResponseEntity.badRequest().body(ApiResponses.fail(
                        "只有「" + Goods.STATUS_ON_SALE + "」的商品可以下架，当前状态是「" + current + "」"));
            }
        } else {
            if (!Goods.STATUS_OFF.equals(current)) {
                return ResponseEntity.badRequest().body(ApiResponses.fail(
                        "只有「" + Goods.STATUS_OFF + "」的商品可以重新上架，当前状态是「" + current + "」"));
            }
        }

        goods.setStatus(target);
        goodsMapper.update(goods);
        return ResponseEntity.ok(ApiResponses.ok(
                Goods.STATUS_OFF.equals(target) ? "商品已下架" : "商品已重新上架"));
    }

    /** 发布 / 编辑共用的字段校验，返回错误文案或 null。 */
    private String validateFields(String title, String category, BigDecimal price,
                                  String description, String courseCode) {
        if (title.isEmpty()) {
            return "请填写商品标题";
        }
        if (title.length() > MAX_TITLE) {
            return "商品标题不能超过 " + MAX_TITLE + " 字";
        }
        if (category.isEmpty()) {
            return "请选择商品分类";
        }
        Category existing = categoryMapper.findByName(category);
        if (existing == null) {
            return "商品分类不存在，请刷新页面后重新选择";
        }
        if (price == null || price.compareTo(BigDecimal.ZERO) < 0) {
            return "请填写正确的价格（不能小于 0）";
        }
        if (description.isEmpty()) {
            return "请填写商品描述";
        }
        if (description.length() > MAX_DESCRIPTION) {
            return "商品描述不能超过 " + MAX_DESCRIPTION + " 字";
        }
        if (courseCode.length() > MAX_COURSE_CODE) {
            return "课程号不能超过 " + MAX_COURSE_CODE + " 字";
        }
        return null;
    }

    /**
     * 校验图片后缀并保存到上传目录，返回可访问的 URL 列表。
     * 校验失败抛 IllegalArgumentException（由调用方转成 400）。
     */
    private List<String> storeImages(MultipartFile[] images) throws Exception {
        List<String> urls = new ArrayList<>();
        if (images == null) {
            return urls;
        }
        // 先全部校验，避免写了一半文件才发现格式不对
        List<String> suffixes = new ArrayList<>();
        for (MultipartFile image : images) {
            if (image == null || image.isEmpty()) {
                continue;
            }
            String original = image.getOriginalFilename();
            String suffix = original == null ? null : StringUtils.getFilenameExtension(original);
            if (suffix == null || !ALLOWED_IMAGE_EXT.contains(suffix.toLowerCase())) {
                throw new IllegalArgumentException("图片只支持 jpg / png / webp / gif 格式");
            }
            suffixes.add(suffix.toLowerCase());
        }
        int index = 0;
        for (MultipartFile image : images) {
            if (image == null || image.isEmpty()) {
                continue;
            }
            String filename = UUID.randomUUID() + "." + suffixes.get(index++);
            File saved = new File(UploadPaths.ensureDir(), filename);
            image.transferTo(saved);
            urls.add("/uploads/" + filename);
        }
        return urls;
    }
}
