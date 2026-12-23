package com.example.demo;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.example.demo.entity.Category;
import com.example.demo.entity.Goods;
import com.example.demo.entity.GoodsImage;
import com.example.demo.entity.User;
import com.example.demo.mapper.CategoryMapper;
import com.example.demo.mapper.GoodsImageMapper;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.UserMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 启动时初始化：内置账号（admin / test）、默认商品分类、示例商品。
 *
 * <p>示例商品从 {@code resources/seed-goods.json} 读，改数据不用改代码。</p>
 */
@Component
public class DataInitializer implements CommandLineRunner {

    private static final Logger logger = LoggerFactory.getLogger(DataInitializer.class);

    private static final String SEED_GOODS_FILE = "seed-goods.json";

    @Autowired
    private GoodsMapper goodsMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private GoodsImageMapper goodsImageMapper;
    @Autowired
    private CategoryMapper categoryMapper;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @Override
    public void run(String... args) throws Exception {
        logger.info("开始初始化数据...");

        ensureCategories();
        // 1) 内置账号：admin（平台管理员）+ test（普通用户）
        User admin = ensureUser("管理员", "admin", "admin123", "admin");
        User testUser = ensureUser("测试用户", "test", "test123", "user");

        // 2) 商品数据：首次启动写入示例库；老库有数据时跳过
        if (goodsMapper.countAll() == 0 && admin != null && testUser != null) {
            Map<String, User> owners = new HashMap<>();
            owners.put("admin", admin);
            owners.put("test", testUser);

            List<SeedGoods> seeds = readSeedGoods();
            if (seeds.isEmpty()) {
                logger.warn("示例商品为空（{} 缺失或格式错误），跳过种子数据初始化", SEED_GOODS_FILE);
            }
            for (SeedGoods seed : seeds) {
                User owner = owners.get(seed.ownerStuid);
                if (owner == null) continue;        // ownerStuid 填错就忽略这条
                Goods g = new Goods();
                g.setTitle(seed.title);
                g.setCategory(seed.category);
                g.setPrice(BigDecimal.valueOf(seed.price));
                g.setDescription(seed.description);
                g.setUserId(owner.getId());
                g.setStatus(Goods.STATUS_ON_SALE);
                g.setCreatedAt(LocalDateTime.now());
                goodsMapper.insert(g);
                if (seed.imageColor != null && seed.imageText != null) {
                    String url = "https://placehold.co/400x400/" + seed.imageColor + "/white?text=" + seed.imageText;
                    GoodsImage img = new GoodsImage();
                    img.setGoodsId(g.getId());
                    img.setImageUrl(url);
                    goodsImageMapper.insert(img);
                }
                logger.info("初始化商品：{}", g.getTitle());
            }
        }

        logger.info("数据初始化完成！");
    }

    /** 首次启动时写入 6 个默认分类，与前端原有写死的分类保持一致。 */
    private void ensureCategories() {
        if (categoryMapper.countAll() > 0) {
            return;
        }
        String[][] seeds = {
                {"电子产品", "📱", "1"},
                {"图书教材", "📚", "2"},
                {"生活用品", "🧺", "3"},
                {"运动户外", "🏀", "4"},
                {"二手家具", "🪑", "5"},
                {"美妆护肤", "💄", "6"}
        };
        LocalDateTime now = LocalDateTime.now();
        for (String[] seed : seeds) {
            Category c = new Category();
            c.setName(seed[0]);
            c.setEmoji(seed[1]);
            c.setSortOrder(Integer.parseInt(seed[2]));
            c.setCreatedAt(now);
            categoryMapper.insert(c);
        }
        logger.info("初始化 {} 个默认商品分类", seeds.length);
    }

    /**
     * 保证账号存在；若老库账号的 role 字段为空（旧库兼容），启动时回填一次。
     * 判据是「这个学号是否已存在」，与表里有多少人无关。
     */
    private User ensureUser(String username, String stuid, String password, String role) {
        User existing = userMapper.findByStuid(stuid);
        if (existing == null) {
            User u = new User();
            u.setUsername(username);
            u.setStuid(stuid);
            // 内置账号也必须存哈希：一次库泄漏就等于把管理员口令白送出去。
            u.setPassword(passwordEncoder.encode(password));
            u.setRole(role);
            u.setVerified(false);
            u.setEnabled(true);
            u.setCreatedAt(LocalDateTime.now());
            userMapper.insert(u);
            logger.info("初始化用户：{}，ID：{}", u.getUsername(), u.getId());
            return u;
        }
        if (role != null && !role.equals(existing.getRole())) {
            existing.setRole(role);
            userMapper.update(existing);
        }
        return existing;
    }

    /**
     * 读取示例商品。刻意不外抛：种子数据只是演示用的锦上添花，
     * 文件缺失或格式错误时降级为「没有示例商品」，而不是让后端起不来。
     */
    private List<SeedGoods> readSeedGoods() {
        try (InputStream in = new ClassPathResource(SEED_GOODS_FILE).getInputStream()) {
            return new ObjectMapper().readValue(in, new TypeReference<List<SeedGoods>>() {});
        } catch (Exception e) {
            logger.warn("读取 {} 失败：{}", SEED_GOODS_FILE, e.getMessage());
            return List.of();
        }
    }

    /** 种子商品 JSON 的字段映射；字段命名直接跟 JSON 走，省一层转换。 */
    public static class SeedGoods {
        public String title;
        public String category;
        public double price;
        public String description;
        public String ownerStuid;
        public String imageColor;
        public String imageText;
    }
}
