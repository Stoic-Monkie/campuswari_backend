package io.github.stoicmonkie.campuswari.media;

import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MediaPropertiesTest {

    private static MediaProperties.S3 s3(String incoming, String publicBucket) {
        return new MediaProperties.S3("https://acct.r2.cloudflarestorage.com", null, incoming, publicBucket, "AKIDEXAMPLE", "SECRETEXAMPLE");
    }

    private static MediaProperties s3Mode(String base, MediaProperties.S3 s3) {
        return new MediaProperties(MediaProperties.Mode.S3, base, null, null, null, null, null, s3);
    }

    @Test
    void memoryModeNeedsNothingAndHasDefaults() {
        MediaProperties p = new MediaProperties(MediaProperties.Mode.MEMORY, null, null, null, null, null, null, null);

        assertThat(p.publicBaseUrl()).isEqualTo("http://localhost/media");
        assertThat(p.maxImageSize()).isEqualTo(DataSize.ofMegabytes(5));
        assertThat(p.maxPixels()).isEqualTo(25_000_000L);
        assertThat(p.maxOutputDimension()).isEqualTo(2048);
        assertThat(p.uploadUrlTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(p.uploadWindow()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void s3ModeAcceptsCompleteSettingsAndTrimsTheBaseUrl() {
        MediaProperties p = s3Mode("https://media.example.edu///", s3("incoming", "public"));

        assertThat(p.publicBaseUrl()).isEqualTo("https://media.example.edu");
        assertThat(p.s3().region()).isEqualTo("auto");
    }

    @Test
    void s3ModeRefusesMissingValues() {
        assertThatThrownBy(() -> s3Mode("https://m.example", new MediaProperties.S3(null, null, "a", "b", "k", "s")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s3Mode("https://m.example", new MediaProperties.S3("https://e", null, null, "b", "k", "s")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s3Mode("https://m.example", new MediaProperties.S3("https://e", null, "a", "b", "", "s")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s3Mode(null, s3("a", "b"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s3Mode("not a url", s3("a", "b"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theTwoBucketsMustDiffer() {
        assertThatThrownBy(() -> s3Mode("https://m.example", s3("same", "same")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("different buckets");
    }

    @Test
    void limitsAreRangeChecked() {
        assertThatThrownBy(() -> new MediaProperties(MediaProperties.Mode.MEMORY, null, DataSize.ofBytes(10), null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MediaProperties(MediaProperties.Mode.MEMORY, null, DataSize.ofMegabytes(50), null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MediaProperties(MediaProperties.Mode.MEMORY, null, null, 10L, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MediaProperties(MediaProperties.Mode.MEMORY, null, null, null, 10, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MediaProperties(MediaProperties.Mode.MEMORY, null, null, null, null, Duration.ofSeconds(1), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MediaProperties(MediaProperties.Mode.MEMORY, null, null, null, null,
                Duration.ofMinutes(10), Duration.ofMinutes(5), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void secretsNeverAppearInToString() {
        MediaProperties p = s3Mode("https://m.example", s3("a", "b"));

        assertThat(p.toString()).doesNotContain("SECRETEXAMPLE").doesNotContain("AKIDEXAMPLE");
        assertThat(p.s3().toString()).doesNotContain("SECRETEXAMPLE").doesNotContain("AKIDEXAMPLE");
    }
}
