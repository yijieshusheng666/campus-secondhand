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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import com.example.demo.auth.PasswordPolicy;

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
 * 启动时初始化：默认分类；显式首装管理员及仅开发/测试环境演示数据。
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

    @Value("${app.bootstrap.admin-stuid:}") private String adminStuid;
    @Value("${app.bootstrap.admin-password:}") private String adminPassword;
    @Value("${app.bootstrap.demo:false}") private boolean demo;
    @Value("${app.bootstrap.demo-password:}") private String demoPassword;
    @Autowired private Environment environment;

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void run(String... args) throws Exception {
        logger.info("开始初始化数据...");

        ensureCategories();
        // Explicit first-install provisioning only. An existing user's role/password is never restored.
        if (demo && (environment.acceptsProfiles(Profiles.of("prod", "production"))
                || !environment.acceptsProfiles(Profiles.of("dev", "test"))))
            throw new IllegalStateException("Demo seeds require the dev or test profile");
        if (adminStuid.isBlank() != adminPassword.isBlank())
            throw new IllegalStateException("Administrator bootstrap requires both stuid and password");
        if (!adminStuid.isBlank() && (!adminStuid.matches("[A-Za-z0-9]{4,20}") || !PasswordPolicy.isStrong(adminPassword)))
            throw new IllegalStateException("Administrator bootstrap credentials are invalid");
        if (demo && !PasswordPolicy.isStrong(demoPassword))
            throw new IllegalStateException("Demo account requires an explicitly configured strong password");

        User admin = null;
        User testUser = null;
        if (userMapper.countAll() == 0 && !adminStuid.isBlank()) {
            admin = ensureUser("管理员", adminStuid, adminPassword, "admin");
            if (demo && !"test".equalsIgnoreCase(adminStuid))
                testUser = ensureUser("测试用户", "test", demoPassword, "user");
        }
        if (userMapper.countAdmins() == 0)
            logger.warn("No administrator account exists. Configure first-install credentials for an empty database or use a trusted operator recovery procedure.");

        // 2) 商品数据：首次启动写入示例库；老库有数据时跳过
        if (demo && goodsMapper.countAll() == 0 && admin != null && testUser != null) {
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
     * 创建首装账号，已存在时不修改角色或密码。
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
        // Never restore privileges or passwords of an existing account.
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
