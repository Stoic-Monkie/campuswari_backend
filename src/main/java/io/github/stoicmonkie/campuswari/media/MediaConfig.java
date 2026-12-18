package io.github.stoicmonkie.campuswari.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Picks the storage implementation from {@code app.media.mode}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaProperties.class)
class MediaConfig {

    private static final Logger log = LoggerFactory.getLogger(MediaConfig.class);

    @Bean
    ObjectStorage objectStorage(MediaProperties props) {
        return switch (props.mode()) {
            case S3 -> {
                log.info("media_storage mode=s3 endpoint={} incomingBucket={} publicBucket={}",
                        props.s3().endpoint(), props.s3().incomingBucket(), props.s3().publicBucket());
                yield S3ObjectStorage.create(props.s3());
            }
            case MEMORY -> {
                log.warn("media_storage mode=memory: uploads are kept in memory only and real clients cannot upload. "
                        + "Never use this in production.");
                yield new InMemoryObjectStorage();
            }
        };
    }
}
