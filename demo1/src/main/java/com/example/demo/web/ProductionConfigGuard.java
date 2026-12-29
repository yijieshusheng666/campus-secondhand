package com.example.demo.web;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

/** Refuse unsafe production startup; no values are echoed to logs or errors. */
public final class ProductionConfigGuard implements EnvironmentPostProcessor, Ordered {
    @Override
    public int getOrder() { return Ordered.LOWEST_PRECEDENCE; }

    /** Runs after config-data loading but before any beans, connections or Flyway migrations. */
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication ignored) {
        if (!env.acceptsProfiles(Profiles.of("prod"))) return;
        require("true".equalsIgnoreCase(env.getProperty("app.auth.cookie-secure")), "app.auth.cookie-secure");
        require(!env.getProperty("app.bootstrap.demo", Boolean.class, false), "app.bootstrap.demo");
        require(!env.getProperty("spring.flyway.baseline-on-migrate", Boolean.class, false),
                "spring.flyway.baseline-on-migrate");
        require("never".equalsIgnoreCase(env.getProperty("spring.sql.init.mode")), "spring.sql.init.mode");
        require(isHttpsOrigin(env.getProperty("app.auth.public-origin", "")), "app.auth.public-origin");
        require(env.getProperty("app.auth.secret", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "app.auth.secret");
        require(env.getProperty("ai.ops.token", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "ai.ops.token");
        require(validKey(env.getProperty("app.order.data-key", "")), "app.order.data-key");
        String identityKey = env.getProperty("app.identity.data-key", "");
        require(identityKey.isBlank() || validKey(identityKey), "app.identity.data-key");
        for (String retention : java.util.List.of("app.order.retention-days",
                "app.identity.retention.unapproved-days", "app.identity.retention.disabled-days",
                "app.identity.retention.audit-evidence-days", "app.identity.retention.access-log-days")) {
            require(validRetention(env.getProperty(retention, "0")), retention);
        }
        String jdbc = env.getProperty("spring.datasource.url", "").toLowerCase(Locale.ROOT);
        require(jdbc.startsWith("jdbc:mysql://")
                        && jdbc.matches(".*[?&]sslmode=(required|verify_ca|verify_identity)(&.*)?")
                        && !jdbc.matches(".*[?&]sslmode=(disabled|preferred)(&.*)?")
                        && !jdbc.contains("usessl=false"),
                "spring.datasource.url (TLS required)");
    }
    private static boolean validRetention(String value) {
        try { int n = Integer.parseInt(value); return n >= 0 && n <= 36500; }
        catch (NumberFormatException e) { return false; }
    }
    private static boolean validKey(String s) {
        try { return Base64.getDecoder().decode(s).length == 32; }
        catch (IllegalArgumentException e) { return false; }
    }
    private static boolean isHttpsOrigin(String s) {
        try {
            URI u = URI.create(s);
            return "https".equals(u.getScheme()) && u.getHost() != null && u.getUserInfo() == null
                    && u.getQuery() == null && u.getFragment() == null
                    && (u.getPath() == null || u.getPath().isEmpty());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
    private static void require(boolean okay, String setting) {
        if (!okay) throw new IllegalStateException("Unsafe production configuration: " + setting);
    }
}
