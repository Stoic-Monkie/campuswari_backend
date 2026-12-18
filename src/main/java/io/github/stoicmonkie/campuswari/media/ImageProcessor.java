package io.github.stoicmonkie.campuswari.media;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * Turns an untrusted upload into a clean image, or refuses it.
 *
 * <p>What this guarantees about the bytes it returns:
 * <ul>
 *   <li>They are produced by our own encoder from decoded pixels, so metadata (EXIF, GPS position, camera
 *       serial, comments) and anything appended to or hidden inside the original file is gone.</li>
 *   <li>The format is decided by the file's magic bytes, must match what the client declared, and is only
 *       JPEG or PNG.</li>
 *   <li>The pixel count is checked from the header <i>before</i> the image is decoded, so a small file that
 *       claims to be enormous cannot exhaust memory.</li>
 *   <li>The EXIF orientation is applied to the pixels, so the picture still looks right without the tag.</li>
 * </ul>
 *
 * <p>Failures throw {@link ImageRejectedException} with a fixed, generic message.
 */
final class ImageProcessor {

    record Processed(byte[] bytes, String contentType, String extension, int width, int height) {
    }

    private static final String JPEG = "image/jpeg";
    private static final String PNG = "image/png";
    private static final float JPEG_QUALITY = 0.85f;

    static {
        // Decode and encode in memory only. The default would spill to temporary files, which the read-only
        // container does not want, and the files are small (at most the configured upload limit).
        ImageIO.setUseCache(false);
    }

    private ImageProcessor() {
    }

    static Processed process(byte[] data, String declaredContentType, long maxPixels, int maxOutputDimension) {
        String sniffed = sniff(data);
        if (sniffed == null || !sniffed.equals(declaredContentType)) {
            throw new ImageRejectedException("The file is not a supported image.");
        }
        int orientation = JPEG.equals(sniffed) ? ExifOrientation.read(data) : 1;

        BufferedImage decoded = decode(data, maxPixels);

        BufferedImage scaled = scaleDown(decoded, maxOutputDimension, PNG.equals(sniffed));
        BufferedImage upright = applyOrientation(scaled, orientation);

        byte[] encoded = JPEG.equals(sniffed) ? encodeJpeg(upright) : encodePng(upright);
        return new Processed(encoded, sniffed, JPEG.equals(sniffed) ? "jpg" : "png",
                upright.getWidth(), upright.getHeight());
    }

    // ---- format ----

    static String sniff(byte[] d) {
        if (d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) {
            return JPEG;
        }
        byte[] png = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        if (d.length >= png.length) {
            for (int i = 0; i < png.length; i++) {
                if (d[i] != png[i]) {
                    return null;
                }
            }
            return PNG;
        }
        return null;
    }

    // ---- decoding ----

    private static BufferedImage decode(byte[] data, long maxPixels) {
        ImageReader reader = null;
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            if (in == null) {
                throw new ImageRejectedException("The file is not a supported image.");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new ImageRejectedException("The file is not a supported image.");
            }
            reader = readers.next();
            reader.setInput(in, true, true);

            long width = reader.getWidth(0);
            long height = reader.getHeight(0);
            if (width < 1 || height < 1 || width * height > maxPixels) {
                throw new ImageRejectedException("The image dimensions are not allowed.");
            }
            BufferedImage image = reader.read(0);
            if (image == null) {
                throw new ImageRejectedException("The file is not a supported image.");
            }
            return image;
        } catch (ImageRejectedException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // Corrupt or hostile data. Nothing from the exception is passed on.
            throw new ImageRejectedException("The file is not a supported image.");
        } finally {
            if (reader != null) {
                reader.dispose();
            }
        }
    }

    // ---- resizing and orientation ----

    private static BufferedImage scaleDown(BufferedImage src, int maxDimension, boolean keepAlpha) {
        int w = src.getWidth();
        int h = src.getHeight();
        int longSide = Math.max(w, h);
        if (longSide <= maxDimension && src.getType() != BufferedImage.TYPE_CUSTOM
                && (src.getType() == BufferedImage.TYPE_INT_ARGB || src.getType() == BufferedImage.TYPE_INT_RGB)) {
            return src;
        }
        double factor = longSide > maxDimension ? (double) maxDimension / longSide : 1.0;
        int nw = Math.max(1, (int) Math.round(w * factor));
        int nh = Math.max(1, (int) Math.round(h * factor));

        BufferedImage out = new BufferedImage(nw, nh, keepAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            if (!keepAlpha) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, nw, nh);
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, nw, nh, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /**
     * Moves pixels so the picture is upright, following the EXIF orientation values 1 to 8. Orientations 5 to 8
     * swap width and height.
     */
    static BufferedImage applyOrientation(BufferedImage src, int orientation) {
        if (orientation < 2 || orientation > 8) {
            return src;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        boolean swap = orientation >= 5;
        BufferedImage out = new BufferedImage(swap ? h : w, swap ? w : h,
                src.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int nx;
                int ny;
                switch (orientation) {
                    case 2 -> { nx = w - 1 - x; ny = y; }
                    case 3 -> { nx = w - 1 - x; ny = h - 1 - y; }
                    case 4 -> { nx = x; ny = h - 1 - y; }
                    case 5 -> { nx = y; ny = x; }
                    case 6 -> { nx = h - 1 - y; ny = x; }
                    case 7 -> { nx = h - 1 - y; ny = w - 1 - x; }
                    default -> { nx = y; ny = w - 1 - x; }   // 8
                }
                out.setRGB(nx, ny, src.getRGB(x, y));
            }
        }
        return out;
    }

    // ---- encoding ----

    private static byte[] encodeJpeg(BufferedImage image) {
        BufferedImage rgb = image;
        if (image.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            try {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
                g.drawImage(image, 0, 0, null);
            } finally {
                g.dispose();
            }
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(ios);
            writer.write(null, new IIOImage(rgb, null, null), param);   // null metadata: nothing is carried over
            ios.flush();
            return out.toByteArray();
        } catch (IOException e) {
            throw new ImageRejectedException("The image could not be processed.");
        } finally {
            writer.dispose();
        }
    }

    private static byte[] encodePng(BufferedImage image) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", out)) {
                throw new ImageRejectedException("The image could not be processed.");
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new ImageRejectedException("The image could not be processed.");
        }
    }
}
