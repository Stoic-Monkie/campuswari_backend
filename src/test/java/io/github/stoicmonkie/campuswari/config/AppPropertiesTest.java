package io.github.stoicmonkie.campuswari.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** Checks that bad or missing settings stop the application from starting. */
class AppPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    private static String[] valid() {
        return new String[]{
                "app.security.jwt.issuer=campuswari",
                "app.security.jwt.algorithm=ES256",
                "app.security.jwt.access-token-ttl=15m",
                "app.security.jwt.refresh-token-ttl=14d",
                "app.security.jwt.private-key=file:./secrets/ec-private.pem",
                "app.security.jwt.public-key=file:./secrets/ec-public.pem",
                "app.security.login.max-failed-attempts=5",
                "app.security.login.lockout-duration=15m",
                "app.security.password.min-length=10",
                "app.security.password.max-length=128",
                "app.security.cors.allowed-origins=http://localhost:3000,https://app.example.edu",
                "app.auth.allowed-email-domains=Example.EDU, college.edu",
                "app.auth.email-verification-ttl=24h",
                "app.auth.password-reset-ttl=30m",
        };
    }

    @Test
    void bindsValidConfiguration() {
        runner.withPropertyValues(valid()).run(context -> {
            assertThat(context).hasNotFailed();
            AppProperties props = context.getBean(AppProperties.class);

            assertThat(props.security().jwt().accessTokenTtl().toMinutes()).isEqualTo(15);
            assertThat(props.security().jwt().refreshTokenTtl().toDays()).isEqualTo(14);
            assertThat(props.security().login().maxFailedAttempts()).isEqualTo(5);
            assertThat(props.security().cors().allowedOrigins())
                    .containsExactly("http://localhost:3000", "https://app.example.edu");
        });
    }

    @Test
    void normalisesEmailDomainsToLowerCaseAndTrims() {
        runner.withPropertyValues(valid()).run(context ->
                assertThat(context.getBean(AppProperties.class).auth().allowedEmailDomains())
                        .containsExactly("example.edu", "college.edu"));
    }

    @Test
    void failsWhenAJwtKeyIsMissing() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.jwt.private-key=")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void failsWhenRequiredSettingsAreMissing() {
        // Only one property present: everything else is missing and must be reported.
        runner.withPropertyValues("app.auth.email-verification-ttl=24h")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsWildcardCorsOrigin() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.cors.allowed-origins=*")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsCorsOriginWithPathOrTrailingSlash() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.cors.allowed-origins=https://app.example.edu/")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsAlgorithmOtherThanEs256() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.jwt.algorithm=HS256")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsRefreshTtlNotLongerThanAccessTtl() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.jwt.refresh-token-ttl=15m")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsNonPositiveDurations() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.login.lockout-duration=0s")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsPasswordMinLongerThanMax() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.password.min-length=64", "app.security.password.max-length=32")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsTooShortPasswordMinimum() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.security.password.min-length=4")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsEmailDomainThatIsNotABareDomain() {
        runner.withPropertyValues(valid())
                .withPropertyValues("app.auth.allowed-email-domains=@college.edu")
                .run(context -> assertThat(context).hasFailed());
    }
}
