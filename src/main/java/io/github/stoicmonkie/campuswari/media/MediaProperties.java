package io.github.stoicmonkie.campuswari.media;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/**
 * Settings under {@code app.media}.
 *
 * <ul>
 *   <li>{@code mode}: {@code s3} (default; Cloudflare R2 or AWS S3, via the S3 API) or {@code memory} (tests and
 *       local development only: files live in the JVM and vanish on restart, and the "upload URL" cannot be
 *       used by a real client). In {@code s3} mode every {@code s3.*} value and {@code publicBaseUrl} must be
 *       set, or the application refuses to start.</li>
 *   <li>{@code publicBaseUrl}: where the public bucket is served from, e.g. {@code https://media.example.edu}
 *       (no trailing slash needed). Stored in {@code posts.image_url} / {@code users.avatar_url}.</li>
 *   <li>{@code maxImageSize}: largest accepted file, checked when asking for a slot, again on the stored
 *       object, and again while reading it (default 5MB).</li>
 *   <li>{@code maxPixels}: width times height above which an image is refused <i>before</i> it is decoded, so a
 *       tiny file that expands to gigabytes of pixels cannot exhaust memory (default 25 million).</li>
 *   <li>{@code maxOutputDimension}: the saved copy is scaled down so neither side exceeds this (default 2048).</li>
 *   <li>{@code uploadUrlTtl}: how long the presigned upload URL works (default 5 minutes).</li>
 *   <li>{@code uploadWindow}: how long after asking for a slot the upload may still be completed (default 15 minutes).</li>
 * </ul>
 */
@ConfigurationProperties("app.media")
public record MediaProperties(Mode mode, String publicBaseUrl, DataSize maxImageSize, Long maxPixels,
                              Integer maxOutputDimension, Duration uploadUrlTtl, Duration uploadWindow, S3 s3) {

    public enum Mode {
        S3,
        MEMORY
    }

    /** Connection details for an S3-compatible service. For R2: endpoint {@code https://<account>.r2.cloudflarestorage.com}, region {@code auto}. */
    public record S3(String endpoint, String region, String incomingBucket, String publicBucket,
                     String accessKeyId, String secretAccessKey) {

        public S3 {
            endpoint = blankToNull(endpoint);
            region = region == null || region.isBlank() ? "auto" : region.strip();
            incomingBucket = blankToNull(incomingBucket);
            publicBucket = blankToNull(publicBucket);
            accessKeyId = blankToNull(accessKeyId);
            secretAccessKey = blankToNull(secretAccessKey);
        }

        /** Never printed: a stray log line or toString must not leak the secret. */
        @Override
        public String toString() {
            return "S3[endpoint=" + endpoint + ", incomingBucket=" + incomingBucket + ", publicBucket=" + publicBucket + "]";
        }
    }

    public MediaProperties {
        mode = mode == null ? Mode.S3 : mode;
        maxImageSize = maxImageSize == null ? DataSize.ofMegabytes(5) : maxImageSize;
        maxPixels = maxPixels == null ? 25_000_000L : maxPixels;
        maxOutputDimension = maxOutputDimension == null ? 2048 : maxOutputDimension;
        uploadUrlTtl = uploadUrlTtl == null ? Duration.ofMinutes(5) : uploadUrlTtl;
        uploadWindow = uploadWindow == null ? Duration.ofMinutes(15) : uploadWindow;
        s3 = s3 == null ? new S3(null, null, null, null, null, null) : s3;

        if (maxImageSize.toBytes() < 1024 || maxImageSize.toBytes() > DataSize.ofMegabytes(20).toBytes()) {
            throw new IllegalArgumentException("app.media.max-image-size must be between 1KB and 20MB");
        }
        if (maxPixels < 1_000 || maxPixels > 100_000_000L) {
            throw new IllegalArgumentException("app.media.max-pixels must be between 1000 and 100000000");
        }
        if (maxOutputDimension < 16 || maxOutputDimension > 8192) {
            throw new IllegalArgumentException("app.media.max-output-dimension must be between 16 and 8192");
        }
        if (uploadUrlTtl.compareTo(Duration.ofSeconds(30)) < 0 || uploadUrlTtl.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("app.media.upload-url-ttl must be between 30s and 1h");
        }
        if (uploadWindow.compareTo(uploadUrlTtl) < 0 || uploadWindow.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("app.media.upload-window must be at least upload-url-ttl and at most 1d");
        }

        publicBaseUrl = blankToNull(publicBaseUrl);
        if (mode == Mode.MEMORY && publicBaseUrl == null) {
            publicBaseUrl = "http://localhost/media";
        }
        if (publicBaseUrl == null) {
            throw new IllegalArgumentException("app.media.public-base-url is required");
        }
        publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
        if (!publicBaseUrl.matches("^https?://[^\\s]+$")) {
            throw new IllegalArgumentException("app.media.public-base-url must be an http(s) URL");
        }
        if (mode == Mode.S3) {
            if (s3.endpoint() == null || s3.incomingBucket() == null || s3.publicBucket() == null
                    || s3.accessKeyId() == null || s3.secretAccessKey() == null) {
                throw new IllegalArgumentException("app.media.mode=s3 needs app.media.s3.endpoint, incoming-bucket, "
                        + "public-bucket, access-key-id and secret-access-key (or set app.media.mode=memory for development)");
            }
            if (s3.incomingBucket().equals(s3.publicBucket())) {
                throw new IllegalArgumentException("app.media.s3.incoming-bucket and public-bucket must be different buckets: "
                        + "raw uploads must never be publicly readable");
            }
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
