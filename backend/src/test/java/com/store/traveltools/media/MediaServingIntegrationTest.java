package com.store.traveltools.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import com.store.traveltools.AbstractIntegrationTest;

// GET /media/{file} over real HTTP, against the test run's media directory. Tomcat and Spring Security's firewall
// both look at the raw path, and MockMvc encodes a path given as text once more ("%2e" becomes "%252e"); Java's
// HttpClient sends it exactly as written.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaServingIntegrationTest extends AbstractIntegrationTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    private static String storeFile(String extension, byte[] content) throws IOException {
        String file = UUID.randomUUID() + "." + extension;
        Files.write(MEDIA_DIR.resolve(file), content);
        return file;
    }

    private HttpRequest.Builder request(String rawPath) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + rawPath));
    }

    private static HttpResponse<byte[]> send(HttpRequest.Builder request) throws Exception {
        return CLIENT.send(request.build(), BodyHandlers.ofByteArray());
    }

    private static String header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name).orElse(null);
    }

    @Test
    void aStoredImage_isServedWithoutLogin_withItsContentTypeNosniffAndLongCaching() throws Exception {
        byte[] webp = TestImages.webpLossy();
        String file = storeFile("webp", webp);

        HttpResponse<byte[]> response = send(request("/media/" + file));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(webp);
        assertThat(header(response, "Content-Type")).isEqualTo("image/webp");
        assertThat(header(response, "X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(header(response, "Cache-Control").split(",\\s*"))
                .contains("public", "max-age=31536000", "immutable")
                .doesNotContain("no-store", "no-cache", "private");
        assertThat(header(response, "Pragma")).isNull();
    }

    @Test
    void jpegAndPng_getTheirContentTypes() throws Exception {
        String jpeg = storeFile("jpg", TestImages.jpeg(4, 4));
        String png = storeFile("png", TestImages.png(4, 4));

        assertThat(header(send(request("/media/" + jpeg)), "Content-Type")).isEqualTo("image/jpeg");
        assertThat(header(send(request("/media/" + png)), "Content-Type")).isEqualTo("image/png");
    }

    @Test
    void anImageTheClientAlreadyHas_isAnsweredWith304_withoutItsContent() throws Exception {
        String file = storeFile("png", TestImages.png(4, 4));
        String lastModified = header(send(request("/media/" + file)), "Last-Modified");

        HttpResponse<byte[]> response = send(request("/media/" + file).header("If-Modified-Since", lastModified));

        assertThat(response.statusCode()).isEqualTo(304);
        assertThat(response.body()).isEmpty();
    }

    @Test
    void anUnknownFile_is404() throws Exception {
        assertThat(send(request("/media/" + UUID.randomUUID() + ".webp")).statusCode()).isEqualTo(404);
    }

    // The media directory holds images, but other files can end up there: only images are public.
    @Test
    void filesThatAreNotImages_areNotServed() throws Exception {
        for (String name : List.of("backup.sql", "page.html", "drawing.svg", ".write-check-1.tmp", ".hidden",
                "no-extension")) {
            Path file = MEDIA_DIR.resolve(name);
            Files.writeString(file, "private");
            try {
                assertThat(send(request("/media/" + name)).statusCode()).as(name).isEqualTo(404);
            } finally {
                Files.delete(file);
            }
        }
    }

    // A file next to the media directory must not be reachable through /media, however the ".." is written. It is
    // named like an image, so that it isn't just its extension that keeps it from being served.
    @Test
    void pathsLeavingTheMediaDirectory_areNotServed() throws Exception {
        // Encoded characters as such do reach the file: the paths below fail for what they contain.
        String stored = storeFile("png", TestImages.png(4, 4));
        assertThat(send(request("/media/" + stored.replace("-", "%2d"))).statusCode()).isEqualTo(200);

        String secretName = "secret-" + UUID.randomUUID() + ".png";
        Path secret = MEDIA_DIR.resolveSibling(secretName);
        Files.writeString(secret, "do not serve");
        try {
            for (String path : List.of(
                    "/media/../" + secretName,
                    "/media/%2e%2e/" + secretName,
                    "/media/..%2f" + secretName,
                    "/media/%2e%2e%2f" + secretName,
                    "/media/..%5c" + secretName,
                    "/media/%252e%252e%252f" + secretName,
                    "/media//../" + secretName,
                    "/media/..;/" + secretName,
                    "/media/../" + MEDIA_DIR.getFileName() + "/../" + secretName)) {
                HttpResponse<byte[]> response = send(request(path));

                assertThat(response.statusCode()).as(path).isBetween(400, 499);
                assertThat(new String(response.body(), StandardCharsets.UTF_8)).as(path)
                        .doesNotContain("do not serve");
            }
        } finally {
            Files.delete(secret);
        }
    }

    @Test
    void writingToMedia_isNotPossible() throws Exception {
        byte[] png = TestImages.png(4, 4);
        String file = storeFile("png", png);

        for (String method : List.of("PUT", "POST", "DELETE", "PATCH")) {
            HttpResponse<byte[]> response = send(
                    request("/media/" + file).method(method, BodyPublishers.ofString("overwritten")));

            assertThat(response.statusCode()).as(method).isEqualTo(405);
            assertThat(MEDIA_DIR.resolve(file)).as(method).hasBinaryContent(png);
        }
    }
}
