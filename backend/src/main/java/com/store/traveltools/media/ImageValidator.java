package com.store.traveltools.media;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

import com.store.traveltools.media.InvalidImageException.Problem;

// Decides whether uploaded bytes are an image the store accepts, cheapest check first:
//  1. size: at most 5 MB (the multipart limit in application.properties rejects larger uploads before they are
//     read; this check keeps the rule true for any caller);
//  2. format: the first bytes must be JPEG, PNG or WebP (ImageType), and a WebP must hold one still image
//     (WebpContainer);
//  3. dimensions: read from the image header, before any pixel is decoded, so a small file that claims a huge
//     image (a "decompression bomb") is rejected without allocating memory for it;
//  4. a full decode: only a file that decodes completely is a usable image.
//
// The file itself is stored unchanged - it isn't re-encoded (see PROJECT.md for why).
public final class ImageValidator {

    public static final int MAX_BYTES = 5 * 1024 * 1024;
    public static final int MAX_DIMENSION = 4096;

    static {
        // ImageIO finds readers through the service loader once, with the class loader of the thread that first uses
        // it. Scanning explicitly makes sure the WebP reader (TwelveMonkeys) is registered whichever thread that is.
        ImageIO.scanForPlugins();
    }

    private ImageValidator() {
    }

    public static ImageType validate(byte[] content) {
        if (content == null || content.length == 0) {
            throw new InvalidImageException(Problem.EMPTY, "The file is empty.");
        }
        if (content.length > MAX_BYTES) {
            throw new InvalidImageException(Problem.TOO_LARGE, "The file is larger than 5 MB.");
        }
        ImageType type = ImageType.detect(content).orElseThrow(() -> new InvalidImageException(
                Problem.UNSUPPORTED_TYPE, "Only JPEG, PNG and WebP images are accepted."));
        if (type == ImageType.WEBP) {
            WebpContainer.check(content);
        }
        ImageReader reader = readerFor(type);
        // In memory: ImageIO.createImageInputStream could buffer the stream in a temporary file.
        try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(content))) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width > MAX_DIMENSION || height > MAX_DIMENSION) {
                throw new InvalidImageException(Problem.DIMENSIONS_TOO_LARGE,
                        "The image is %d x %d pixels; at most %d x %d are accepted."
                                .formatted(width, height, MAX_DIMENSION, MAX_DIMENSION));
            }
            // A decoder reports some damage only as a warning and still returns an image - Java's JPEG reader
            // returns a truncated file with its missing part grey. Here any warning rejects the file.
            reader.addIIOReadWarningListener((source, warning) -> {
                throw corrupt();
            });
            reader.read(0);
            return type;
        } catch (InvalidImageException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // Decoders fail on damaged data with IOExceptions but also with arbitrary runtime exceptions.
            throw corrupt();
        } finally {
            reader.dispose();
        }
    }

    private static ImageReader readerFor(ImageType type) {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(type.imageIoFormat());
        if (!readers.hasNext()) {
            throw new IllegalStateException("No ImageIO reader is installed for " + type);
        }
        return readers.next();
    }

    private static InvalidImageException corrupt() {
        return new InvalidImageException(Problem.CORRUPT, "The file is damaged or not a valid image.");
    }
}
