package com.example.demo.web;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProductionConfigGuardTest {
    private MockEnvironment production() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("app.auth.cookie-secure", "true")
                .withProperty("app.bootstrap.demo", "false")
                .withProperty("spring.flyway.baseline-on-migrate", "false")
                .withProperty("spring.sql.init.mode", "never")
                .withProperty("app.auth.public-origin", "https://secondhand.example.edu")
                .withProperty("app.auth.secret", "test-only-auth-secret-not-production")
                .withProperty("ai.ops.token", "test-only-ai-token-not-for-production")
                .withProperty("app.order.data-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
                .withProperty("spring.datasource.url", "jdbc:mysql://private-db/secondhand?sslMode=VERIFY_IDENTITY");
        env.setActiveProfiles("prod");
        return env;
    }

    @Test void acceptsExplicitSecureConfiguration() {
        assertThatCode(() -> new ProductionConfigGuard().postProcessEnvironment(production(), null))
            .doesNotThrowAnyException();
    }
    @Test void refusesUnsafeCookieAndAutomaticBaseline() {
        assertThatThrownBy(() -> new ProductionConfigGuard().postProcessEnvironment(production()
                .withProperty("app.auth.cookie-secure", "false"), null))
            .hasMessageContaining("app.auth.cookie-secure");
        assertThatThrownBy(() -> new ProductionConfigGuard().postProcessEnvironment(production()
                .withProperty("spring.flyway.baseline-on-migrate", "true"), null))
            .hasMessageContaining("spring.flyway.baseline-on-migrate");
    }
    @Test void refusesUnencryptedDatabaseAndMissingEncryptionKey() {
        assertThatThrownBy(() -> new ProductionConfigGuard().postProcessEnvironment(production()
                .withProperty("spring.datasource.url", "jdbc:mysql://private-db/test?sslMode=DISABLED"), null))
            .hasMessageContaining("spring.datasource.url");
        assertThatThrownBy(() -> new ProductionConfigGuard().postProcessEnvironment(production()
                .withProperty("app.order.data-key", "invalid"), null))
            .hasMessageContaining("app.order.data-key");
        assertThatThrownBy(() -> new ProductionConfigGuard().postProcessEnvironment(production()
                .withProperty("app.identity.data-key", "invalid"), null))
            .hasMessageContaining("app.identity.data-key");
        assertThatThrownBy(() -> new ProductionConfigGuard().postProcessEnvironment(production()
                .withProperty("app.order.retention-days", "-1"), null))
            .hasMessageContaining("app.order.retention-days");
    }
}
