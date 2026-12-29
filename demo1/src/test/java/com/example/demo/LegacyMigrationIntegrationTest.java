package com.example.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.sql.Connection;
import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * Real MySQL verification of migration on valid historical and inconsistent fixtures.
 * Requires two NEW disposable databases whose names are deliberately different from production.
 * Never drops or cleans anything; rerun with fresh empty databases.
 */
@EnabledIfEnvironmentVariable(named = "CAMPUS_LEGACY_DB_URL",
    matches = "jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/campus_legacy_ci_test([?].*)?")
@EnabledIfEnvironmentVariable(named = "CAMPUS_INVALID_LEGACY_DB_URL",
    matches = "jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/campus_legacy_ci_invalid([?].*)?")
class LegacyMigrationIntegrationTest {
    private final String user = System.getenv("CAMPUS_TEST_DB_USER");
    private final String password = System.getenv("CAMPUS_TEST_DB_PASSWORD");

    @Test
    void validLegacyDataConvertedWithoutFakingPaymentOrIdentity() throws Exception {
        String url = System.getenv("CAMPUS_LEGACY_DB_URL");
        seedLegacy(url, false);
        Flyway flyway = flyway(url);
        flyway.baseline();
        flyway.migrate();
        flyway.validate();
        try (Connection con = connection(url)) {
            assertThat(text(con, "SELECT status FROM goods WHERE id=1")).isEqualTo("已预订");
            assertThat(text(con, "SELECT verification_status FROM users WHERE id=1")).isEqualTo("PENDING");
            assertThat(text(con, "SELECT verified FROM users WHERE id=1")).isIn("0","false");
            assertThat(text(con, "SELECT event_type FROM order_state_events WHERE order_id=1")).isEqualTo("LEGACY_SNAPSHOT");
            assertThat(text(con, "SELECT COUNT(*) FROM orders")).isEqualTo("1");
        }
    }

    @Test
    void duplicateActiveOrdersStopPreflightBeforeBusinessChanges() throws Exception {
        String url = System.getenv("CAMPUS_INVALID_LEGACY_DB_URL");
        seedLegacy(url, true);
        Flyway flyway = flyway(url);
        flyway.baseline();
        assertThatThrownBy(flyway::migrate).isInstanceOf(FlywayException.class);
        try (Connection con = connection(url)) {
            assertThat(text(con, "SELECT COUNT(*) FROM orders")).isEqualTo("2");
            assertThat(text(con, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='auth_sessions'")).isEqualTo("0");
            assertThat(text(con, "SELECT status FROM goods WHERE id=1")).isEqualTo("已售");
        }
    }

    private Flyway flyway(String url) {
        return Flyway.configure().dataSource(url, user, password).locations("classpath:db/migration")
                .baselineVersion("1").baselineOnMigrate(false).cleanDisabled(true).load();
    }

    private Connection connection(String url) throws Exception {
        return DriverManager.getConnection(url, user, password);
    }

    private void seedLegacy(String url, boolean invalid) throws Exception {
        try (Connection con = connection(url)) {
            assertThat(text(con, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()"))
                    .as("Use a new empty disposable test database").isEqualTo("0");
            ScriptUtils.executeSqlScript(con, new ClassPathResource("db/migration/V1__baseline.sql"));
            try (var stmt = con.createStatement()) {
                stmt.executeUpdate("INSERT INTO users(id,username,stuid,password,verified,verified_at,real_name,role,enabled,created_at) VALUES " +
                        "(1,'seller','auditSeller','test-fixture-only',1,NOW(),'Test Name','user',1,NOW())," +
                        "(2,'buyer','auditBuyer','test-fixture-only',0,NULL,NULL,'user',1,NOW())," +
                        "(3,'buyer2','auditBuyer2','test-fixture-only',0,NULL,NULL,'user',1,NOW())");
                stmt.executeUpdate("INSERT INTO categories(id,name,sort_order,created_at) VALUES(1,'category',1,NOW())");
                stmt.executeUpdate("INSERT INTO goods(id,title,category,price,description,user_id,status,created_at) VALUES(1,'fixture','category',20,'fixture description',1,'已售',NOW())");
                stmt.executeUpdate("INSERT INTO orders(id,goods_id,goods_title,goods_price,buyer_id,seller_id,status,escrow_status,created_at) VALUES(1,1,'fixture',20,2,1,'待付款','未付款',NOW())");
                if (invalid) stmt.executeUpdate("INSERT INTO orders(id,goods_id,goods_title,goods_price,buyer_id,seller_id,status,escrow_status,created_at) VALUES(2,1,'duplicate fixture',20,3,1,'待付款','未付款',NOW())");
            }
        }
    }

    private String text(Connection con, String sql) throws Exception {
        try (var stmt = con.createStatement(); var rows = stmt.executeQuery(sql)) {
            assertThat(rows.next()).isTrue();
            return rows.getString(1);
        }
    }
}
