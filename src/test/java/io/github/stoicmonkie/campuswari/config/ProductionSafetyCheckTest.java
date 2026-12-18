package io.github.stoicmonkie.campuswari.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSafetyCheckTest {

    private static MockEnvironment safe() {
        return new MockEnvironment()
                .withProperty("app.mail.mode", "smtp")
                .withProperty("app.mail.frontend-base-url", "https://app.example.edu")
                .withProperty("app.media.mode", "s3")
                .withProperty("app.abuse.enabled", "true")
                .withProperty("app.abuse.trusted-proxies", "172.28.7.0/24")
                .withProperty("app.security.cors.allowed-origins", "https://app.example.edu,https://www.example.edu");
    }

    private static ProductionSafetyCheck check(MockEnvironment env) {
        return new ProductionSafetyCheck(env);
    }

    @Test
    void aSafeConfigurationHasNoProblemsAndNoWarnings() {
        ProductionSafetyCheck check = check(safe());

        assertThat(check.problems()).isEmpty();
        assertThat(check.warnings()).isEmpty();
        assertThatCode(check::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void developmentOnlyModesAreRefused() {
        assertThat(check(safe().withProperty("app.mail.mode", "log")).problems()).anyMatch(p -> p.contains("app.mail.mode"));
        assertThat(check(safe().withProperty("app.media.mode", "memory")).problems()).anyMatch(p -> p.contains("app.media.mode"));
        assertThat(check(safe().withProperty("app.abuse.enabled", "false")).problems()).anyMatch(p -> p.contains("app.abuse.enabled"));
    }

    @Test
    void theLocalProfileCannotRunInProduction() {
        MockEnvironment env = safe();
        env.setActiveProfiles("prod", "local");

        assertThat(check(env).problems()).anyMatch(p -> p.contains("'local'"));
    }

    @Test
    void theOpenApiProfileCannotRunInProduction() {
        MockEnvironment env = safe();
        env.setActiveProfiles("prod", "openapi");

        assertThat(check(env).problems()).anyMatch(p -> p.contains("'openapi'"));
    }

    @Test
    void frontendAndCorsOriginsMustBePublicHttps() {
        assertThat(check(safe().withProperty("app.mail.frontend-base-url", "http://app.example.edu")).problems())
                .anyMatch(p -> p.contains("frontend-base-url"));
        for (String bad : new String[]{"http://app.example.edu", "https://localhost:3000", "https://127.0.0.1",
                "https://app.example.edu,http://localhost:3000", "not a url", "*"}) {
            assertThat(check(safe().withProperty("app.security.cors.allowed-origins", bad)).problems())
                    .as(bad).anyMatch(p -> p.contains("cors"));
        }
    }

    @Test
    void startupFailsWithAllProblemsListedAndNoValues() {
        MockEnvironment env = safe()
                .withProperty("app.mail.mode", "log")
                .withProperty("app.security.cors.allowed-origins", "http://secret-host.internal");

        assertThatThrownBy(check(env)::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.mail.mode")
                .hasMessageContaining("cors")
                .hasMessageNotContaining("secret-host");
    }

    @Test
    void anEmptyTrustedProxyListIsOnlyAWarning() {
        ProductionSafetyCheck check = check(safe().withProperty("app.abuse.trusted-proxies", ""));

        assertThat(check.problems()).isEmpty();
        assertThat(check.warnings()).hasSize(1);
        assertThatCode(check::afterPropertiesSet).doesNotThrowAnyException();
    }
}
