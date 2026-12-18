package io.github.stoicmonkie.campuswari.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Settings under {@code app.request}.
 *
 * <p>{@code maxBodySize}: the largest request body the API will read (default 64 KB, allowed 1 KB to 1 MB).
 * Images never go through the API (they are uploaded straight to object storage), so JSON bodies are small:
 * a post of 8000 characters is at most about 32 KB even in the widest UTF-8 characters.
 */
@ConfigurationProperties("app.request")
public record RequestLimitProperties(DataSize maxBodySize) {

    public RequestLimitProperties {
        maxBodySize = maxBodySize == null ? DataSize.ofKilobytes(64) : maxBodySize;
        if (maxBodySize.toBytes() < 1024 || maxBodySize.toBytes() > DataSize.ofMegabytes(1).toBytes()) {
            throw new IllegalArgumentException("app.request.max-body-size must be between 1KB and 1MB");
        }
    }
}
