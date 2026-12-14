package com.store.traveltools.media;

import java.util.Arrays;
import java.util.Optional;

// The image formats an upload may have. A file's format is recognized from its first bytes (its "magic number"),
// never from its name or the Content-Type the client sent, and the stored file gets this format's extension - which
// is also what the served Content-Type is derived from. SVG is deliberately not accepted: it is a document that can
// carry scripts.
public enum ImageType {

    JPEG("jpg", "jpeg"),
    PNG("png", "png"),
    WEBP("webp", "webp");

    private static final byte[] JPEG_START = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG_START = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    // A WebP file is a RIFF container: "RIFF", the 4-byte container size, then "WEBP".
    private static final byte[] RIFF = {'R', 'I', 'F', 'F'};
    private static final byte[] WEBP_TAG = {'W', 'E', 'B', 'P'};

    private final String extension;
    private final String imageIoFormat;

    ImageType(String extension, String imageIoFormat) {
        this.extension = extension;
        this.imageIoFormat = imageIoFormat;
    }

    public String extension() {
        return extension;
    }

    // The name ImageIO knows this format's reader by.
    String imageIoFormat() {
        return imageIoFormat;
    }

    // Only says which decoder to try: whether the file really is a valid image of this type, ImageValidator decides
    // by decoding it.
    public static Optional<ImageType> detect(byte[] content) {
        if (startsWith(content, 0, JPEG_START)) {
            return Optional.of(JPEG);
        }
        if (startsWith(content, 0, PNG_START)) {
            return Optional.of(PNG);
        }
        if (startsWith(content, 0, RIFF) && startsWith(content, 8, WEBP_TAG)) {
            return Optional.of(WEBP);
        }
        return Optional.empty();
    }

    private static boolean startsWith(byte[] content, int offset, byte[] expected) {
        return content.length >= offset + expected.length
                && Arrays.equals(content, offset, offset + expected.length, expected, 0, expected.length);
    }
}
