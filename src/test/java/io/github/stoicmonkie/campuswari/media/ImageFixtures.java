package io.github.stoicmonkie.campuswari.media;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/** Builds small test images in memory. */
final class ImageFixtures {

    private ImageFixtures() {
    }

    /** A solid-colour JPEG. */
    static byte[] jpeg(int width, int height, Color color) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        return write(img, "jpeg");
    }

    /** Top-left quadrant red, everything else blue. Used to see which way an image was rotated. */
    static byte[] quadrantJpeg(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, width, height);
        g.setColor(Color.RED);
        g.fillRect(0, 0, width / 2, height / 2);
        g.dispose();
        return write(img, "jpeg");
    }

    /** A PNG with a semi-transparent fill (alpha 128). */
    static byte[] translucentPng(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(10, 200, 30, 128));
        g.fillRect(0, 0, width, height);
        g.dispose();
        return write(img, "png");
    }

    /**
     * Inserts an EXIF segment right after the JPEG start marker, carrying {@code orientation} and a recognisable
     * text (standing in for GPS data) so a test can check it is gone afterwards.
     */
    static byte[] withExif(byte[] jpeg, int orientation, String secretText) {
        byte[] secret = secretText.getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        // little-endian TIFF header, IFD at offset 8
        tiff.writeBytes(new byte[]{'I', 'I', 42, 0, 8, 0, 0, 0});
        tiff.writeBytes(new byte[]{2, 0});                                   // two entries
        tiff.writeBytes(new byte[]{0x12, 0x01, 3, 0, 1, 0, 0, 0, (byte) orientation, 0, 0, 0});   // orientation
        tiff.writeBytes(new byte[]{(byte) 0x0E, 0x01, 2, 0, (byte) (secret.length + 1), 0, 0, 0, 38, 0, 0, 0}); // ImageDescription at offset 38
        tiff.writeBytes(new byte[]{0, 0, 0, 0});                             // next IFD: none
        tiff.writeBytes(secret);
        tiff.write(0);

        byte[] exifHeader = {'E', 'x', 'i', 'f', 0, 0};
        int length = 2 + exifHeader.length + tiff.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);
        out.write(0xFF);
        out.write(0xE1);
        out.write(length >> 8);
        out.write(length & 0xFF);
        out.writeBytes(exifHeader);
        out.writeBytes(tiff.toByteArray());
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    static byte[] append(byte[] data, String trailing) {
        byte[] extra = trailing.getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[data.length + extra.length];
        System.arraycopy(data, 0, out, 0, data.length);
        System.arraycopy(extra, 0, out, data.length, extra.length);
        return out;
    }

    /** A PNG that is only a signature and a header claiming the given size: tiny file, enormous claimed image. */
    static byte[] pngHeaderOnly(int width, int height) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        byte[] ihdr = new byte[13];
        putInt(ihdr, 0, width);
        putInt(ihdr, 4, height);
        ihdr[8] = 8;    // bit depth
        ihdr[9] = 2;    // colour type: RGB
        byte[] type = {'I', 'H', 'D', 'R'};
        byte[] length = new byte[4];
        putInt(length, 0, ihdr.length);
        out.writeBytes(length);
        out.writeBytes(type);
        out.writeBytes(ihdr);
        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(ihdr);
        byte[] crcBytes = new byte[4];
        putInt(crcBytes, 0, (int) crc.getValue());
        out.writeBytes(crcBytes);
        return out.toByteArray();
    }

    static BufferedImage read(byte[] data) {
        try {
            return ImageIO.read(new java.io.ByteArrayInputStream(data));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static boolean contains(byte[] data, String text) {
        byte[] needle = text.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= data.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static byte[] write(BufferedImage img, String format) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, format, out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void putInt(byte[] b, int pos, int v) {
        b[pos] = (byte) (v >>> 24);
        b[pos + 1] = (byte) (v >>> 16);
        b[pos + 2] = (byte) (v >>> 8);
        b[pos + 3] = (byte) v;
    }
}
