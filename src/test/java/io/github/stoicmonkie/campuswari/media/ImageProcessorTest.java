package io.github.stoicmonkie.campuswari.media;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImageProcessorTest {

    private static final long MAX_PIXELS = 25_000_000L;
    private static final int MAX_DIM = 2048;

    private static ImageProcessor.Processed process(byte[] data, String type) {
        return ImageProcessor.process(data, type, MAX_PIXELS, MAX_DIM);
    }

    private static boolean isReddish(int rgb) {
        return ((rgb >> 16) & 0xFF) > 180 && (rgb & 0xFF) < 100;
    }

    private static boolean isBluish(int rgb) {
        return (rgb & 0xFF) > 180 && ((rgb >> 16) & 0xFF) < 100;
    }

    // ---- metadata and hidden content ----

    @Test
    void exifMetadataIsRemoved() {
        byte[] original = ImageFixtures.withExif(ImageFixtures.jpeg(40, 30, Color.GREEN), 1, "GPS-LAT-12.345");
        assertThat(ImageFixtures.contains(original, "GPS-LAT-12.345")).isTrue();   // the fixture really carries it

        ImageProcessor.Processed result = process(original, "image/jpeg");

        assertThat(ImageFixtures.contains(result.bytes(), "GPS-LAT-12.345")).isFalse();
        assertThat(ImageFixtures.contains(result.bytes(), "Exif")).isFalse();
        assertThat(result.contentType()).isEqualTo("image/jpeg");
        assertThat(result.extension()).isEqualTo("jpg");
        assertThat(ImageFixtures.read(result.bytes())).isNotNull();
    }

    @Test
    void bytesAppendedAfterTheImageAreDropped() {
        byte[] polyglot = ImageFixtures.append(ImageFixtures.jpeg(32, 32, Color.GRAY), "<script>TRAILER-PAYLOAD</script>");
        byte[] png = ImageFixtures.append(ImageFixtures.translucentPng(16, 16), "<script>TRAILER-PAYLOAD</script>");

        assertThat(ImageFixtures.contains(process(polyglot, "image/jpeg").bytes(), "TRAILER-PAYLOAD")).isFalse();
        assertThat(ImageFixtures.contains(process(png, "image/png").bytes(), "TRAILER-PAYLOAD")).isFalse();
    }

    // ---- orientation ----

    @Test
    void orientation6RotatesThePixelsAndSwapsTheSides() {
        byte[] original = ImageFixtures.withExif(ImageFixtures.quadrantJpeg(64, 32), 6, "x");

        ImageProcessor.Processed result = process(original, "image/jpeg");

        assertThat(result.width()).isEqualTo(32);
        assertThat(result.height()).isEqualTo(64);
        BufferedImage out = ImageFixtures.read(result.bytes());
        assertThat(out.getWidth()).isEqualTo(32);
        assertThat(out.getHeight()).isEqualTo(64);
        // the red top-left quadrant moves to the top-right after a 90 degree clockwise turn
        assertThat(isReddish(out.getRGB(24, 8))).isTrue();
        assertThat(isBluish(out.getRGB(4, 8))).isTrue();
        assertThat(isBluish(out.getRGB(24, 48))).isTrue();
    }

    @Test
    void orientation3TurnsTheImageHalfAround() {
        byte[] original = ImageFixtures.withExif(ImageFixtures.quadrantJpeg(64, 32), 3, "x");

        BufferedImage out = ImageFixtures.read(process(original, "image/jpeg").bytes());

        assertThat(out.getWidth()).isEqualTo(64);
        assertThat(isReddish(out.getRGB(48, 24))).isTrue();   // bottom-right now
        assertThat(isBluish(out.getRGB(16, 8))).isTrue();
    }

    @Test
    void noOrientationLeavesTheImageAlone() {
        BufferedImage out = ImageFixtures.read(process(ImageFixtures.quadrantJpeg(64, 32), "image/jpeg").bytes());

        assertThat(out.getWidth()).isEqualTo(64);
        assertThat(isReddish(out.getRGB(16, 8))).isTrue();
    }

    @Test
    void malformedExifIsIgnoredNotFatal() {
        byte[] jpeg = ImageFixtures.jpeg(20, 20, Color.RED);
        // an APP1 segment that claims to be longer than the file
        byte[] broken = new byte[jpeg.length + 10];
        System.arraycopy(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0x7F, (byte) 0xFF, 'E', 'x', 'i', 'f', 0, 0},
                0, broken, 0, 12);
        System.arraycopy(jpeg, 2, broken, 12, jpeg.length - 2);

        assertThat(ExifOrientation.read(broken)).isEqualTo(1);
        assertThat(ExifOrientation.read(new byte[]{(byte) 0xFF, (byte) 0xD8})).isEqualTo(1);
    }

    // ---- PNG ----

    @Test
    void pngKeepsItsTransparency() {
        ImageProcessor.Processed result = process(ImageFixtures.translucentPng(20, 10), "image/png");

        assertThat(result.contentType()).isEqualTo("image/png");
        assertThat(result.extension()).isEqualTo("png");
        BufferedImage out = ImageFixtures.read(result.bytes());
        int alpha = (out.getRGB(5, 5) >>> 24) & 0xFF;
        assertThat(alpha).isBetween(120, 136);
    }

    // ---- size ----

    @Test
    void largeImagesAreScaledDownKeepingTheirShape() {
        ImageProcessor.Processed result = process(ImageFixtures.jpeg(3000, 1000, Color.ORANGE), "image/jpeg");

        assertThat(result.width()).isEqualTo(2048);
        assertThat(result.height()).isBetween(680, 686);
        BufferedImage out = ImageFixtures.read(result.bytes());
        assertThat(out.getWidth()).isEqualTo(2048);
    }

    @Test
    void smallImagesAreNotEnlarged() {
        ImageProcessor.Processed result = process(ImageFixtures.jpeg(100, 50, Color.ORANGE), "image/jpeg");

        assertThat(result.width()).isEqualTo(100);
        assertThat(result.height()).isEqualTo(50);
    }

    @Test
    void tooManyPixelsIsRefusedBeforeDecoding() {
        // 60000 x 60000 would need about 14 GB if decoded; the file is a few dozen bytes
        byte[] bomb = ImageFixtures.pngHeaderOnly(60_000, 60_000);
        assertThat(bomb.length).isLessThan(100);

        assertThatThrownBy(() -> process(bomb, "image/png"))
                .isInstanceOf(ImageRejectedException.class)
                .hasMessage("The image dimensions are not allowed.");
    }

    @Test
    void pixelCapIsConfigurable() {
        assertThatThrownBy(() -> ImageProcessor.process(ImageFixtures.jpeg(100, 100, Color.RED), "image/jpeg", 5_000, MAX_DIM))
                .isInstanceOf(ImageRejectedException.class);
    }

    // ---- what is not an image ----

    @Test
    void declaredTypeMustMatchTheRealFormat() {
        assertThatThrownBy(() -> process(ImageFixtures.translucentPng(10, 10), "image/jpeg"))
                .isInstanceOf(ImageRejectedException.class);
        assertThatThrownBy(() -> process(ImageFixtures.jpeg(10, 10, Color.RED), "image/png"))
                .isInstanceOf(ImageRejectedException.class);
    }

    @Test
    void otherFormatsAndNonImagesAreRefused() {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        byte[] gif = "GIF89a\u0001\u0000\u0001\u0000".getBytes(StandardCharsets.ISO_8859_1);
        byte[] webp = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1);
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8);

        for (byte[] data : new byte[][]{html, gif, webp, svg, new byte[0], new byte[]{(byte) 0xFF}}) {
            assertThatThrownBy(() -> process(data, "image/jpeg")).isInstanceOf(ImageRejectedException.class);
            assertThatThrownBy(() -> process(data, "image/png")).isInstanceOf(ImageRejectedException.class);
        }
    }

    @Test
    void truncatedAndCorruptImagesAreRefusedWithAGenericMessage() {
        byte[] jpeg = ImageFixtures.jpeg(200, 200, Color.MAGENTA);
        byte[] truncated = java.util.Arrays.copyOf(jpeg, 120);
        byte[] header = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4, 5, 6, 7, 8};

        assertThatThrownBy(() -> process(truncated, "image/jpeg")).isInstanceOf(ImageRejectedException.class)
                .hasMessage("The file is not a supported image.");
        assertThatThrownBy(() -> process(header, "image/jpeg")).isInstanceOf(ImageRejectedException.class)
                .hasMessage("The file is not a supported image.");
    }
}
