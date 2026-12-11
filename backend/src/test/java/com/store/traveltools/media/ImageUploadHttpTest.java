package com.store.traveltools.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import com.store.traveltools.AbstractIntegrationTest;

// Uploads over real HTTP against the embedded server, as a logged-in admin. The multipart limits are enforced by the
// servlet container (Tomcat) while it reads the request, which MockMvc, having no container, skips. Each test has
// its own admin, category, and product, which stay in the test run's database like those of other committing tests.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ImageUploadHttpTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "a-long-admin-password";
    private static final int FIVE_MB = 5_242_880;

    @LocalServerPort
    private int port;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private RestClient client;
    private String username;
    private String csrfToken;
    private String sessionId;
    private String categoryImage;
    private String productImages;
    private Long categoryId;
    private Long productId;

    // The last one: login clears the old XSRF-TOKEN cookie and then sets a new one.
    private static String cookie(ResponseEntity<?> response, String name) {
        List<String> cookies = response.getHeaders().getOrDefault(HttpHeaders.SET_COOKIE, List.of());
        String header = cookies.stream().filter(cookie -> cookie.startsWith(name + "="))
                .reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("No " + name + " cookie in " + cookies));
        return header.substring(name.length() + 1, header.indexOf(';'));
    }

    @BeforeEach
    void createFixtures_andLogIn() {
        String unique = UUID.randomUUID().toString().substring(0, 8);
        username = "admin-" + unique;
        jdbcTemplate.update("INSERT INTO admin_users (username, password_hash) VALUES (?, ?)", username,
                passwordEncoder.encode(PASSWORD));
        categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, slug, description) VALUES (?, ?, 'Fixture.') RETURNING id",
                Long.class, "Upload " + unique, "upload-" + unique);
        productId = insertProduct("upload-" + unique, "[]");
        categoryImage = "/api/admin/categories/" + categoryId + "/image";
        productImages = "/api/admin/products/" + productId + "/images";

        // Error statuses are returned rather than thrown, so the tests can look at them.
        client = RestClient.builder().baseUrl("http://localhost:" + port)
                .defaultStatusHandler(status -> true, (request, response) -> { }).build();
        String loginToken = cookie(client.get().uri("/api/admin/auth/csrf").retrieve().toBodilessEntity(),
                "XSRF-TOKEN");
        ResponseEntity<String> login = client.post().uri("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header(HttpHeaders.COOKIE, "XSRF-TOKEN=" + loginToken)
                .header("X-XSRF-TOKEN", loginToken)
                .body("username=" + username + "&password=" + PASSWORD)
                .retrieve().toEntity(String.class);
        csrfToken = cookie(login, "XSRF-TOKEN");
        sessionId = cookie(login, "JSESSIONID");
    }

    private Long insertProduct(String slug, String images) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO products (category_id, name, slug, short_description, description, images)
                VALUES (?, ?, ?, 'Short.', 'Full.', ?::jsonb) RETURNING id
                """, Long.class, categoryId, "Product " + slug, slug, images);
    }

    // As a browser sends a chosen file. Content null leaves the file out, alt null the text.
    private static MultiValueMap<String, Object> form(byte[] content, String alt) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        if (content != null) {
            HttpHeaders partHeaders = new HttpHeaders();
            partHeaders.setContentType(MediaType.IMAGE_JPEG);
            // The part's file name comes from the resource.
            form.add("file", new HttpEntity<>(new ByteArrayResource(content) {
                @Override
                public String getFilename() {
                    return "photo.jpg";
                }
            }, partHeaders));
        }
        if (alt != null) {
            HttpHeaders partHeaders = new HttpHeaders();
            partHeaders.setContentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8));
            form.add("alt", new HttpEntity<>(alt, partHeaders));
        }
        return form;
    }

    private ResponseEntity<String> send(HttpMethod method, String uri, MultiValueMap<String, Object> form,
            String session, String csrfHeader) {
        RestClient.RequestBodySpec request = client.method(method).uri(uri).headers(headers -> {
            headers.add(HttpHeaders.COOKIE, "XSRF-TOKEN=" + csrfToken + (session == null ? "" : "; JSESSIONID="
                    + session));
            if (csrfHeader != null) {
                headers.add("X-XSRF-TOKEN", csrfHeader);
            }
        });
        if (form != null) {
            request.contentType(MediaType.MULTIPART_FORM_DATA).body(form);
        }
        return request.retrieve().toEntity(String.class);
    }

    private ResponseEntity<String> setCategoryImage(byte[] content) {
        return send(HttpMethod.PUT, categoryImage, form(content, null), sessionId, csrfToken);
    }

    private ResponseEntity<String> addProductImage(String uri, byte[] content, String alt) {
        return send(HttpMethod.POST, uri, form(content, alt), sessionId, csrfToken);
    }

    private static void assertError(ResponseEntity<String> response, int status, String code) {
        assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(status);
        assertThat(response.getBody()).contains("\"code\":\"" + code + "\"");
    }

    private String storedCategoryImage() {
        return jdbcTemplate.queryForObject("SELECT image_file FROM categories WHERE id = ?", String.class,
                categoryId);
    }

    // Everything an upload could change: both references and the files in the media directory.
    private List<Object> state() throws IOException {
        try (Stream<Path> files = Files.list(MEDIA_DIR)) {
            return List.of(String.valueOf(storedCategoryImage()),
                    jdbcTemplate.queryForList("SELECT id, images::text FROM products WHERE category_id = ? ORDER BY id",
                            categoryId),
                    files.map(Path::getFileName).map(Path::toString).sorted().toList());
        }
    }

    // The largest accepted file also has to fit into the request limit, with the form data around it. It is a PNG
    // sent as photo.jpg, image/jpeg: what it contains decides.
    @Test
    void aFileOfExactlyFiveMegabytes_isStoredUnderItsRealType_andServed() {
        byte[] png = TestImages.pngOfSize(FIVE_MB);

        ResponseEntity<String> response = setCategoryImage(png);

        assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(200);
        String file = storedCategoryImage();
        assertThat(file).endsWith(".png");
        assertThat(response.getBody()).contains("\"imageUrl\":\"/media/" + file + "\"");
        ResponseEntity<byte[]> served = client.get().uri("/media/" + file).retrieve().toEntity(byte[].class);
        assertThat(served.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(served.getBody()).isEqualTo(png);
    }

    // Persian text in a multipart field arrives as it was sent.
    @Test
    void aProductImage_isStoredWithItsAltText() {
        ResponseEntity<String> response = addProductImage(productImages, TestImages.webp("lossy-64x48"),
                "چادر ۳ نفره");

        assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(201);
        var stored = jdbcTemplate.queryForMap(
                "SELECT images -> 0 ->> 'file' AS file, images -> 0 ->> 'alt' AS alt FROM products WHERE id = ?",
                productId);
        assertThat(stored.get("alt")).isEqualTo("چادر ۳ نفره");
        assertThat(MEDIA_DIR.resolve((String) stored.get("file")))
                .hasBinaryContent(TestImages.webp("lossy-64x48"));
    }

    // Replacing and removing only change the reference. (Committed, unlike in AdminCategoryServiceTest.)
    @Test
    void replacingAndRemovingACategoryImage_keepsTheFilesOfEarlierImages() {
        setCategoryImage(TestImages.png(5, 5));
        String first = storedCategoryImage();

        setCategoryImage(TestImages.png(6, 6));
        String second = storedCategoryImage();
        assertThat(second).isNotEqualTo(first);

        assertThat(send(HttpMethod.DELETE, categoryImage, null, sessionId, csrfToken).getStatusCode().value())
                .isEqualTo(200);
        assertThat(storedCategoryImage()).isNull();
        assertThat(MEDIA_DIR.resolve(first)).hasBinaryContent(TestImages.png(5, 5));
        assertThat(MEDIA_DIR.resolve(second)).hasBinaryContent(TestImages.png(6, 6));
    }

    // Just over the file limit, and as large as an unedited camera photo: both must get the error response, not a
    // connection closed while the client is still sending.
    @Test
    void largerFiles_get413_andKeepTheCurrentImage() throws IOException {
        setCategoryImage(TestImages.png(5, 5));
        List<Object> before = state();

        assertError(setCategoryImage(TestImages.pngOfSize(FIVE_MB + 1)), 413, "IMAGE_TOO_LARGE");
        assertError(setCategoryImage(TestImages.pngOfSize(15 * 1024 * 1024)), 413, "IMAGE_TOO_LARGE");
        assertThat(state()).isEqualTo(before);
    }

    // The whole way from the request to the error response, once per reason an upload is rejected for.
    @Test
    void rejectedUploads_getTheirStatusAndCode_andChangeNothing() throws IOException {
        setCategoryImage(TestImages.png(5, 5));
        addProductImage(productImages, TestImages.png(5, 5), null);
        String image = "{\"file\": \"x.webp\", \"alt\": null}";
        Long fullProduct = insertProduct("full-" + username,
                "[" + String.join(",", Collections.nCopies(8, image)) + "]");
        byte[] valid = TestImages.png(5, 5);
        byte[] gif = "GIF89a, or so it says".getBytes(StandardCharsets.US_ASCII);
        List<Object> before = state();

        assertError(setCategoryImage(new byte[0]), 400, "INVALID_IMAGE");
        assertError(setCategoryImage(TestImages.truncated(TestImages.jpeg(200, 200))), 400, "INVALID_IMAGE");
        assertError(setCategoryImage(TestImages.webp("lossy-4097x16")), 400, "INVALID_IMAGE");
        assertError(setCategoryImage(gif), 415, "UNSUPPORTED_IMAGE_TYPE");
        assertError(addProductImage(productImages, gif, null), 415, "UNSUPPORTED_IMAGE_TYPE");
        assertError(addProductImage(productImages, null, "only a text"), 400, "REQUEST_ERROR");
        assertError(addProductImage(productImages, valid, "a".repeat(251)), 400, "VALIDATION_ERROR");
        assertError(addProductImage("/api/admin/products/" + Long.MAX_VALUE + "/images", valid, null), 404,
                "NOT_FOUND");
        assertError(addProductImage("/api/admin/products/" + fullProduct + "/images", valid, null), 409, "CONFLICT");

        assertThat(state()).isEqualTo(before);
    }

    // A non-admin account doesn't exist yet; that only the ADMIN role may use /api/admin is covered by
    // AdminUserControllerTest.
    @Test
    void uploadsWithoutAValidLoginOrCsrfToken_areRejected_andChangeNothing() throws IOException {
        List<Object> before = state();
        MultiValueMap<String, Object> form = form(TestImages.png(5, 5), null);

        assertError(send(HttpMethod.POST, productImages, form, null, csrfToken), 401, "UNAUTHORIZED");
        assertError(send(HttpMethod.POST, productImages, form, sessionId, null), 403, "CSRF_INVALID");
        assertError(send(HttpMethod.POST, productImages, form, sessionId, "wrong"), 403, "CSRF_INVALID");
        // Like a password change or disabling the admin: sessions from before it are no longer valid.
        jdbcTemplate.update("UPDATE admin_users SET credentials_version = credentials_version + 1 WHERE username = ?",
                username);
        assertError(send(HttpMethod.POST, productImages, form, sessionId, csrfToken), 401, "SESSION_EXPIRED");

        assertThat(state()).isEqualTo(before);
    }
}
