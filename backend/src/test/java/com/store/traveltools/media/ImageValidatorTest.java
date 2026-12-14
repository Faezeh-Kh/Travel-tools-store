package com.store.traveltools.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.store.traveltools.media.InvalidImageException.Problem;

// The limits are written out (5 MB, 4096 pixels) rather than taken from ImageValidator, so that changing a constant
// there by accident fails here.
class ImageValidatorTest {

    private static final int FIVE_MB = 5_242_880;

    @Test
    void jpegPngAndWebp_areAccepted_andRecognizedFromTheirContent() {
        assertThat(ImageValidator.validate(TestImages.jpeg(40, 30))).isEqualTo(ImageType.JPEG);
        assertThat(ImageValidator.validate(TestImages.png(40, 30))).isEqualTo(ImageType.PNG);
        assertThat(ImageValidator.validate(TestImages.webpLossy())).isEqualTo(ImageType.WEBP);
        assertThat(ImageValidator.validate(TestImages.webpLossless())).isEqualTo(ImageType.WEBP);
    }

    // The variants WebP has beyond the plain lossy and lossless file: transparency and the extended container with
    // metadata.
    @ParameterizedTest
    @ValueSource(strings = {"lossy-64x48", "lossy-alpha-64x48", "lossless-alpha-64x48", "lossy-exif-64x48"})
    void webpVariants_areAccepted(String name) {
        assertThat(ImageValidator.validate(TestImages.webp(name))).isEqualTo(ImageType.WEBP);
    }

    // Real product photos, as an admin would upload them.
    @Test
    void theDevelopmentCatalogsPhotos_areAccepted() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("dev-media"))) {
            List<Path> photos = files.filter(Files::isRegularFile).toList();
            assertThat(photos).isNotEmpty().allSatisfy(
                    photo -> assertThat(ImageValidator.validate(Files.readAllBytes(photo))).isEqualTo(ImageType.WEBP));
        }
    }

    // Only the first frame of an animation would be checked, and the store has no use for moving product photos.
    @Test
    void animatedWebp_isRejectedAsUnsupported() {
        assertProblem(TestImages.webp("animated-16x16"), Problem.UNSUPPORTED_TYPE);
    }

    @Test
    void emptyContent_isRejected() {
        assertProblem(new byte[0], Problem.EMPTY);
        assertProblem(null, Problem.EMPTY);
    }

    @Test
    void size_upToFiveMegabytes_isAccepted_andOneByteMoreIsRejectedBeforeDecoding() {
        byte[] largest = TestImages.pngOfSize(FIVE_MB);
        assertThat(largest).hasSize(FIVE_MB);
        assertThat(ImageValidator.validate(largest)).isEqualTo(ImageType.PNG);

        assertProblem(TestImages.pngOfSize(FIVE_MB + 1), Problem.TOO_LARGE);
    }

    // Cameras append previews and other data of their own, so data after the image's end is accepted. It is served
    // as an image only (Content-Type from the extension, nosniff).
    @Test
    void dataAfterTheEndOfTheImage_isAccepted() {
        byte[] extra = "some trailing data".getBytes(StandardCharsets.US_ASCII);

        assertThat(ImageValidator.validate(TestImages.concat(TestImages.jpeg(10, 10), extra)))
                .isEqualTo(ImageType.JPEG);
        assertThat(ImageValidator.validate(TestImages.concat(TestImages.png(10, 10), extra)))
                .isEqualTo(ImageType.PNG);
        assertThat(ImageValidator.validate(TestImages.concat(TestImages.webp("lossy-64x48"), extra)))
                .isEqualTo(ImageType.WEBP);
    }

    @Test
    void otherFormats_areRejectedAsUnsupported() {
        assertProblem("just some text".getBytes(StandardCharsets.UTF_8), Problem.UNSUPPORTED_TYPE);
        assertProblem("""
                <svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>
                """.getBytes(StandardCharsets.UTF_8), Problem.UNSUPPORTED_TYPE);
        assertProblem("GIF89a".getBytes(StandardCharsets.US_ASCII), Problem.UNSUPPORTED_TYPE);
        // A RIFF container that isn't WebP (a WAV file).
        assertProblem("RIFF\0\0\0\0WAVEfmt ".getBytes(StandardCharsets.US_ASCII), Problem.UNSUPPORTED_TYPE);
    }

    @Test
    void dimensions_upTo4096_areAccepted_andOnePixelMoreInEitherDirectionIsRejected() {
        assertThat(ImageValidator.validate(TestImages.png(4096, 4096))).isEqualTo(ImageType.PNG);

        assertProblem(TestImages.png(4097, 1), Problem.DIMENSIONS_TOO_LARGE);
        assertProblem(TestImages.png(1, 4097), Problem.DIMENSIONS_TOO_LARGE);

        assertThat(ImageValidator.validate(TestImages.jpeg(4096, 1))).isEqualTo(ImageType.JPEG);
        assertThat(ImageValidator.validate(TestImages.jpeg(1, 4096))).isEqualTo(ImageType.JPEG);
        assertProblem(TestImages.jpeg(4097, 1), Problem.DIMENSIONS_TOO_LARGE);
        assertProblem(TestImages.jpeg(1, 4097), Problem.DIMENSIONS_TOO_LARGE);

        assertThat(ImageValidator.validate(TestImages.webp("lossy-4096x4096"))).isEqualTo(ImageType.WEBP);
        assertProblem(TestImages.webp("lossy-4097x16"), Problem.DIMENSIONS_TOO_LARGE);
        assertProblem(TestImages.webp("lossy-16x4097"), Problem.DIMENSIONS_TOO_LARGE);
    }

    // A few bytes claiming 100000 x 100000 pixels: decoding would need about 40 GB. The header check rejects it
    // without decoding - a decode attempt would fail differently (out of memory, or as damaged data).
    @Test
    void aSmallFileClaimingHugeDimensions_isRejectedFromItsHeader() {
        assertProblem(TestImages.pngClaiming(100_000, 100_000), Problem.DIMENSIONS_TOO_LARGE);
        assertProblem(TestImages.jpegClaiming(65_000, 65_000), Problem.DIMENSIONS_TOO_LARGE);
        assertProblem(TestImages.webpClaiming(16_000, 16_000), Problem.DIMENSIONS_TOO_LARGE);
    }

    // An extended WebP states its size twice: for the canvas and in the image itself. The decoder reports the
    // canvas but allocates memory for the image, so a small canvas must not hide a larger image or a second one.
    @Test
    void aWebpHidingALargerImageBehindASmallCanvas_isRejected() {
        byte[] large = TestImages.chunks(TestImages.webp("lossy-4097x16"));
        byte[] small = TestImages.chunks(TestImages.webp("lossy-64x48"));
        byte[] canvas = TestImages.webpCanvas(64, 48);

        assertThat(ImageValidator.validate(TestImages.webpOf(canvas, small))).isEqualTo(ImageType.WEBP);
        assertProblem(TestImages.webpOf(canvas, large), Problem.CORRUPT);
        assertProblem(TestImages.webpOf(canvas, small, large), Problem.CORRUPT);
    }

    @Test
    void aWebpWithABrokenContainer_isRejectedAsCorrupt() {
        // No image in it at all.
        assertProblem(TestImages.webpOf(TestImages.webpCanvas(64, 48)), Problem.CORRUPT);
        // The file (offset 4) or its image chunk (offset 16) claims to be longer than it is.
        for (int lengthField : new int[] {4, 16}) {
            byte[] webp = TestImages.webp("lossy-64x48");
            ByteBuffer.wrap(webp).order(ByteOrder.LITTLE_ENDIAN).putInt(lengthField, 0x7FFFFFF0);
            assertProblem(webp, Problem.CORRUPT);
        }
    }

    // One flipped bit inside the compressed data of an otherwise complete file.
    @Test
    void aPngWithDamagedImageData_isRejectedAsCorrupt() {
        byte[] png = TestImages.png(200, 200);
        png[png.length / 2] ^= 0x10;

        assertProblem(png, Problem.CORRUPT);
    }

    @Test
    void truncatedOrDamagedFiles_areRejectedAsCorrupt() {
        // Java's JPEG reader decodes a truncated file with only a warning; the validator treats that as damage.
        assertProblem(TestImages.truncated(TestImages.jpeg(200, 200)), Problem.CORRUPT);
        assertProblem(TestImages.truncated(TestImages.png(200, 200)), Problem.CORRUPT);
        assertProblem(TestImages.truncated(TestImages.webpLossy()), Problem.CORRUPT);
        // The right first bytes followed by garbage.
        assertProblem(withGarbageAfter(TestImages.jpeg(10, 10), 3), Problem.CORRUPT);
        assertProblem(withGarbageAfter(TestImages.png(10, 10), 8), Problem.CORRUPT);
        assertProblem(withGarbageAfter(TestImages.webpLossy(), 12), Problem.CORRUPT);
    }

    private static byte[] withGarbageAfter(byte[] image, int keep) {
        byte[] damaged = Arrays.copyOf(image, 200);
        Arrays.fill(damaged, keep, damaged.length, (byte) 0x5A);
        return damaged;
    }

    private static void assertProblem(byte[] content, Problem problem) {
        assertThatThrownBy(() -> ImageValidator.validate(content))
                .isInstanceOfSatisfying(InvalidImageException.class,
                        e -> assertThat(e.getProblem()).isEqualTo(problem));
    }
}
