package io.github.stoicmonkie.campuswari.config;

import io.github.stoicmonkie.campuswari.abuse.AbuseProperties;
import io.github.stoicmonkie.campuswari.mail.AppMailProperties;
import io.github.stoicmonkie.campuswari.mail.MailCredentials;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the property records as beans so they can be injected anywhere. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AppProperties.class, AppMailProperties.class, MailCredentials.class, AbuseProperties.class})
public class PropertiesConfig {
}
