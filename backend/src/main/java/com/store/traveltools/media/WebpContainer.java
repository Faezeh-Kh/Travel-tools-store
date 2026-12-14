package com.store.traveltools.media;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import com.store.traveltools.media.InvalidImageException.Problem;

// Checks the structure of a WebP file, which the decoder doesn't: it also "decodes" a file without an image, and it
// trusts the size in the outer header while allocating memory for the size in the image itself, so a small file
// could get around the dimension limit. ImageValidator runs this first.
//
// A WebP file is "RIFF", the length of what follows (4 bytes, little-endian), "WEBP", and then chunks: a 4-letter
// type, the data's length, the data, and a padding byte if that length is odd. The image is in a "VP8 " (lossy) or
// "VP8L" (lossless) chunk. An extended file starts with a "VP8X" chunk: feature flags and the size of the canvas.
final class WebpContainer {

    private static final int ANIMATION_FLAG = 0x02;

    private WebpContainer() {
    }

    // Accepts only a file with exactly one image, as large as its canvas if it has one.
    static void check(byte[] content) {
        ByteBuffer file = ByteBuffer.wrap(content).order(ByteOrder.LITTLE_ENDIAN);
        long end = 8 + Integer.toUnsignedLong(file.getInt(4));
        require(end <= content.length);

        Size canvas = null;
        Size image = null;
        long position = 12;
        while (position + 8 <= end) {
            int data = (int) position + 8;
            long length = Integer.toUnsignedLong(file.getInt((int) position + 4));
            require(data + length <= end);
            switch (new String(content, (int) position, 4, StandardCharsets.US_ASCII)) {
                case "VP8X" -> {
                    require(length >= 10);
                    if ((content[data] & ANIMATION_FLAG) != 0) {
                        throw new InvalidImageException(Problem.UNSUPPORTED_TYPE, "Animated images are not accepted.");
                    }
                    // Two 3-byte numbers, each one less than the size it stands for.
                    canvas = new Size((file.getInt(data + 4) & 0xFFFFFF) + 1, (file.getInt(data + 6) >>> 8) + 1);
                }
                case "VP8 " -> {
                    require(image == null && length >= 10);
                    image = new Size(file.getShort(data + 6) & 0x3FFF, file.getShort(data + 8) & 0x3FFF);
                }
                case "VP8L" -> {
                    require(image == null && length >= 5);
                    int size = file.getInt(data + 1); // 14 bits each, also one less
                    image = new Size((size & 0x3FFF) + 1, (size >>> 14 & 0x3FFF) + 1);
                }
                default -> {
                    // Color profile, metadata, transparency, or something unknown: none of them is an image.
                }
            }
            position = data + length + (length & 1);
        }
        require(image != null && (canvas == null || canvas.equals(image)));
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new InvalidImageException(Problem.CORRUPT, "The file is damaged or not a valid image.");
        }
    }

    private record Size(int width, int height) {
    }
}
