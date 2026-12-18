package io.github.stoicmonkie.campuswari.web;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the settings here (not in {@code PropertiesConfig}) so the slim property tests do not load them. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RequestLimitProperties.class)
class WebLimitsConfig {
}
