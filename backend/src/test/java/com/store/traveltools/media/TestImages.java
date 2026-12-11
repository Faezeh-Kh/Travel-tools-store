package com.store.traveltools.media;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;
import java.util.zip.CRC32;

import javax.imageio.ImageIO;

// Image files for tests. JPEG and PNG are built in memory. Java can't write WebP, so the WebP images are real files
// made with libwebp: two of 1 x 1 pixel embedded here, the others in src/test/resources/images.
public final class TestImages {

    // A lossy (VP8) and a lossless (VP8L) WebP, 1 x 1 pixel each.
    private static final String WEBP_LOSSY = "UklGRiIAAABXRUJQVlA4IBYAAAAwAQCdASoBAAEADsD+JaQAA3AAAAAA";
    private static final String WEBP_LOSSLESS = "UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==";

    private TestImages() {
    }

    public static byte[] jpeg(int width, int height) {
        return write(noise(width, height), "jpeg");
    }

    public static byte[] png(int width, int height) {
        return write(solid(width, height), "png");
    }

    public static byte[] webpLossy() {
        return Base64.getDecoder().decode(WEBP_LOSSY);
    }

    public static byte[] webpLossless() {
        return Base64.getDecoder().decode(WEBP_LOSSLESS);
    }

    // A WebP from src/test/resources/images; the names say what each one is.
    public static byte[] webp(String name) {
        try (InputStream in = TestImages.class.getResourceAsStream("/images/" + name + ".webp")) {
            if (in == null) {
                throw new IllegalArgumentException("No test image " + name);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // A complete WebP file around the given chunks (see chunks()).
    public static byte[] webpOf(byte[]... chunks) {
        byte[] body = concat(chunks);
        byte[] header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .put(ascii("RIFF")).putInt(4 + body.length).put(ascii("WEBP")).array();
        return concat(header, body);
    }

    // Everything after a WebP file's 12-byte header; for a simple file, its one image chunk.
    public static byte[] chunks(byte[] webp) {
        return Arrays.copyOfRange(webp, 12, webp.length);
    }

    // The header chunk of an extended WebP, without any feature flags: just the canvas size.
    public static byte[] webpCanvas(int width, int height) {
        ByteBuffer chunk = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
                .put(ascii("VP8X")).putInt(10).putInt(0);
        for (int size : new int[] {width - 1, height - 1}) {
            chunk.put((byte) size).put((byte) (size >> 8)).put((byte) (size >> 16));
        }
        return chunk.array();
    }

    // A valid PNG of exactly the given size: a chunk of random bytes, of a type readers must skip, fills it up.
    public static byte[] pngOfSize(int size) {
        byte[] png = png(8, 8);
        int end = png.length - 12; // the IEND chunk: length, type and checksum, no data
        byte[] filler = new byte[size - png.length - 12];
        new Random(42).nextBytes(filler);
        byte[] typeAndData = concat(ascii("teSt"), filler);
        CRC32 crc = new CRC32();
        crc.update(typeAndData);
        return concat(Arrays.copyOf(png, end), ByteBuffer.allocate(4).putInt(filler.length).array(), typeAndData,
                ByteBuffer.allocate(4).putInt((int) crc.getValue()).array(), Arrays.copyOfRange(png, end, png.length));
    }

    // A 1 x 1 PNG whose header claims the given dimensions: its few bytes would decode into a huge image, so it
    // must be rejected from the header alone. The header's checksum is recomputed, so the header itself is valid.
    public static byte[] pngClaiming(int width, int height) {
        byte[] png = png(1, 1);
        // Signature (8 bytes), chunk length (4), "IHDR" (4), then width and height (4 each); the CRC covers the
        // chunk type and its 13 data bytes and follows them.
        ByteBuffer buffer = ByteBuffer.wrap(png);
        buffer.putInt(16, width);
        buffer.putInt(20, height);
        CRC32 crc = new CRC32();
        crc.update(png, 12, 17);
        buffer.putInt(29, (int) crc.getValue());
        return png;
    }

    // A small JPEG whose frame header claims the given dimensions (at most 65535, what the format can express).
    public static byte[] jpegClaiming(int width, int height) {
        byte[] jpeg = jpeg(8, 8);
        // Segments follow each other: 0xFF, marker, 2-byte length. 0xC0 is the frame header: after marker and
        // length it has the precision (1 byte), then height and width (2 each).
        int segment = 2;
        while ((jpeg[segment + 1] & 0xFF) != 0xC0) {
            segment += 2 + ByteBuffer.wrap(jpeg).getShort(segment + 2);
        }
        ByteBuffer.wrap(jpeg).putShort(segment + 5, (short) height).putShort(segment + 7, (short) width);
        return jpeg;
    }

    // A small lossy WebP whose frame header claims the given dimensions (at most 16383, what the format can express).
    public static byte[] webpClaiming(int width, int height) {
        byte[] webp = webp("lossy-64x48");
        // File header (12 bytes), chunk header (8), frame tag and start code (6), then width and height (2 each).
        ByteBuffer.wrap(webp).order(ByteOrder.LITTLE_ENDIAN).putShort(26, (short) width).putShort(28, (short) height);
        return webp;
    }

    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    public static byte[] truncated(byte[] image) {
        return Arrays.copyOf(image, image.length / 2);
    }

    private static BufferedImage solid(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(new Color(40, 120, 80));
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        return image;
    }

    // Noise doesn't compress, so a truncated JPEG really misses image data.
    private static BufferedImage noise(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(42);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, random.nextInt(0x1000000));
            }
        }
        return image;
    }

    private static byte[] write(BufferedImage image, String format) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!ImageIO.write(image, format, out)) {
                throw new IllegalStateException("No ImageIO writer for " + format);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
