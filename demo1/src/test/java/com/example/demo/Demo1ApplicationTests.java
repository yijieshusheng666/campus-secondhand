package com.example.demo;

import static org.assertj.core.api.Assertions.assertThat;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.flywaydb.core.Flyway;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "CAMPUS_TEST_DB_URL",
    matches = "jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/campus_audit_test([?].*)?")
class Demo1ApplicationTests {
    @DynamicPropertySource
    static void configureTestDatabase(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("CAMPUS_TEST_DB_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("CAMPUS_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("CAMPUS_TEST_DB_PASSWORD"));
        properties.add("app.auth.secret", () -> "test-only-secret-with-32-plus-characters");
        properties.add("app.auth.cookie-secure", () -> "false");
        properties.add("app.order.data-key", () -> "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        properties.add("ai.ops.token", () -> "test-only-internal-token-not-used-in-prod");
        properties.add("app.bootstrap.admin-stuid", () -> "");
        properties.add("app.bootstrap.admin-password", () -> "");
        properties.add("app.bootstrap.demo", () -> "false");
    }

    @Autowired DataSource dataSource;
    @Autowired Flyway flyway;

    @Test
    void contextLoadsAndMigrationsValidate() throws Exception {
        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT COUNT(*) FROM categories");
             var rs = statement.executeQuery()) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isGreaterThan(0);
        }
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(flyway.info().current()).isNotNull();
        flyway.validate();
    }
}
