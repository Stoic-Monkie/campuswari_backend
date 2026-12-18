package io.github.stoicmonkie.campuswari.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * With the {@code prod} profile, refuses to start if a setting is one that is only meant for development.
 * A wrong value in production is far worse than an app that will not start and says why.
 *
 * <p>The messages name the setting, never its value (some of them are credentials or addresses).
 */
@Component
@Profile("prod")
class ProductionSafetyCheck implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(ProductionSafetyCheck.class);

    private final Environment env;

    ProductionSafetyCheck(Environment env) {
        this.env = env;
    }

    @Override
    public void afterPropertiesSet() {
        warnings().forEach(w -> log.warn("production_warning {}", w));
        List<String> problems = problems();
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Unsafe configuration for the prod profile: " + String.join("; ", problems));
        }
    }

    List<String> problems() {
        List<String> problems = new ArrayList<>();

        if (env.acceptsProfiles(Profiles.of("local"))) {
            problems.add("the 'local' profile must not be active together with 'prod'");
        }
        if (env.acceptsProfiles(Profiles.of("openapi"))) {
            problems.add("the 'openapi' profile must not be active together with 'prod' (it publishes the API description)");
        }
        if ("log".equalsIgnoreCase(env.getProperty("app.mail.mode", "smtp"))) {
            problems.add("app.mail.mode must not be 'log' (emails would only be written to the log)");
        }
        if ("memory".equalsIgnoreCase(env.getProperty("app.media.mode", "s3"))) {
            problems.add("app.media.mode must not be 'memory' (uploads would not really be stored)");
        }
        if (!env.getProperty("app.abuse.enabled", Boolean.class, true)) {
            problems.add("app.abuse.enabled must not be false (rate limiting would be off)");
        }
        if (!env.getProperty("app.mail.frontend-base-url", "").startsWith("https://")) {
            problems.add("app.mail.frontend-base-url must be an https:// address (it is put in emailed links)");
        }

        List<String> origins = Binder.get(env).bind("app.security.cors.allowed-origins", Bindable.listOf(String.class))
                .orElse(List.of());
        for (String origin : origins) {
            if (!isSafeOrigin(origin)) {
                problems.add("app.security.cors.allowed-origins must contain only public https:// origins (no http, no localhost)");
                break;
            }
        }
        return problems;
    }

    List<String> warnings() {
        List<String> warnings = new ArrayList<>();
        if (env.getProperty("app.abuse.trusted-proxies", "").isBlank()) {
            warnings.add("app.abuse.trusted-proxies is empty: if a proxy or tunnel is in front of the app, every user "
                    + "will look like one address to the rate limiter. Set TRUSTED_PROXIES to the proxy's address.");
        }
        return warnings;
    }

    private static boolean isSafeOrigin(String origin) {
        try {
            URI uri = URI.create(origin.trim());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null) {
                return false;
            }
            String h = host.toLowerCase();
            return !(h.equals("localhost") || h.endsWith(".localhost") || h.startsWith("127.") || h.equals("::1")
                    || h.equals("0.0.0.0"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
