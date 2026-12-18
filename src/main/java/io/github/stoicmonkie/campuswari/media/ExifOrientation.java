package io.github.stoicmonkie.campuswari.media;

/**
 * Reads the EXIF "orientation" tag (0x0112) from a JPEG, and nothing else. Every read is bounds-checked, so
 * malformed or hostile data gives 1 ("no rotation") rather than an exception or a long loop.
 */
final class ExifOrientation {

    private ExifOrientation() {
    }

    /** @return 1 to 8, or 1 when there is no usable tag */
    static int read(byte[] d) {
        try {
            int pos = 2;   // after FFD8
            int segments = 0;
            while (pos + 4 <= d.length && segments++ < 64) {
                if ((d[pos] & 0xFF) != 0xFF) {
                    return 1;
                }
                int marker = d[pos + 1] & 0xFF;
                if (marker == 0xFF) {
                    pos++;
                    continue;
                }
                if (marker == 0xDA || marker == 0xD9) {   // start of scan / end: no more metadata
                    return 1;
                }
                int length = u16(d, pos + 2, false);
                if (length < 2 || pos + 2 + length > d.length) {
                    return 1;
                }
                if (marker == 0xE1 && length >= 8 && isExifHeader(d, pos + 4)) {
                    return fromTiff(d, pos + 10, pos + 2 + length);
                }
                pos += 2 + length;
            }
        } catch (RuntimeException e) {
            return 1;
        }
        return 1;
    }

    private static boolean isExifHeader(byte[] d, int p) {
        return d[p] == 'E' && d[p + 1] == 'x' && d[p + 2] == 'i' && d[p + 3] == 'f' && d[p + 4] == 0 && d[p + 5] == 0;
    }

    private static int fromTiff(byte[] d, int tiff, int end) {
        if (tiff + 8 > end) {
            return 1;
        }
        boolean little;
        if (d[tiff] == 'I' && d[tiff + 1] == 'I') {
            little = true;
        } else if (d[tiff] == 'M' && d[tiff + 1] == 'M') {
            little = false;
        } else {
            return 1;
        }
        if (u16(d, tiff + 2, little) != 42) {
            return 1;
        }
        long ifd = u32(d, tiff + 4, little);
        if (ifd < 8 || tiff + ifd + 2 > end) {
            return 1;
        }
        int p = (int) (tiff + ifd);
        int entries = u16(d, p, little);
        p += 2;
        for (int i = 0; i < entries && i < 512; i++, p += 12) {
            if (p + 12 > end) {
                return 1;
            }
            if (u16(d, p, little) == 0x0112) {
                int type = u16(d, p + 2, little);
                long count = u32(d, p + 4, little);
                if (type != 3 || count != 1) {
                    return 1;
                }
                int value = u16(d, p + 8, little);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    private static int u16(byte[] d, int p, boolean little) {
        int a = d[p] & 0xFF;
        int b = d[p + 1] & 0xFF;
        return little ? (b << 8) | a : (a << 8) | b;
    }

    private static long u32(byte[] d, int p, boolean little) {
        long r = 0;
        for (int i = 0; i < 4; i++) {
            int b = d[little ? p + 3 - i : p + i] & 0xFF;
            r = (r << 8) | b;
        }
        return r;
    }
}
