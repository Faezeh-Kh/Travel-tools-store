package com.store.traveltools.product;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.store.traveltools.admin.AdminUserDetailsService;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.InvalidImageException;
import com.store.traveltools.media.InvalidImageException.Problem;
import com.store.traveltools.product.dto.AdminProductImageResponse;
import com.store.traveltools.product.dto.ProductImagesRequest;
import com.store.traveltools.security.AdminSessionVersionFilter;
import com.store.traveltools.security.SecurityConfig;

// The HTTP contract of the product image endpoints, set up like AdminProductControllerTest. A real upload over
// HTTP, including the servlet container's size limit, is covered by ImageUploadHttpTest.
@Import(SecurityConfig.class)
@WebMvcTest(AdminProductImageController.class)
class AdminProductImageControllerTest {

    private static final String URI = "/api/admin/products/3/images";
    private static final byte[] CONTENT = {1, 2, 3};
    private static final List<AdminProductImageResponse> IMAGES =
            List.of(new AdminProductImageResponse("a.webp", "/media/a.webp", "جلو"));

    @Autowired
    private MockMvcTester mockMvc;

    @MockitoBean
    private AdminProductImageService adminProductImageService;

    @MockitoBean
    private AdminUserDetailsService adminUserDetailsService;

    @BeforeEach
    void everySessionIsCurrent() {
        given(adminUserDetailsService.isCurrent(anyString(), anyLong())).willReturn(true);
    }

    private static MockHttpSession adminSession() {
        MockHttpSession session = new MockHttpSession();
        AdminSessionVersionFilter.rememberCredentialsVersion(session, 0);
        return session;
    }

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "photo.jpg", "image/jpeg", CONTENT);
    }

    @Test
    void anonymousCaller_isRejectedWith401_onEveryEndpoint() {
        mockMvc.post().uri(URI).multipart().file(file()).with(csrf().asHeader())
                .assertThat().hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
        mockMvc.delete().uri(URI + "/a.webp").with(csrf().asHeader())
                .assertThat().hasStatus(401);
        mockMvc.put().uri(URI).with(csrf().asHeader())
                .contentType(MediaType.APPLICATION_JSON).content("{\"images\": []}")
                .assertThat().hasStatus(401);
        verifyNoInteractions(adminProductImageService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void withoutCsrfToken_everyEndpointIsRejectedWith403() {
        mockMvc.post().uri(URI).multipart().file(file()).session(adminSession())
                .assertThat().hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        mockMvc.delete().uri(URI + "/a.webp").session(adminSession())
                .assertThat().hasStatus(403);
        mockMvc.put().uri(URI).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"images\": []}")
                .assertThat().hasStatus(403);
        verifyNoInteractions(adminProductImageService);
    }

    // Only the bytes and the alt text reach the service: the client's file name and Content-Type are ignored.
    @Test
    @WithMockUser(roles = "ADMIN")
    void addImage_passesTheContentAndAltText_andReturns201WithTheImages() {
        given(adminProductImageService.addImage(3L, CONTENT, "جلو")).willReturn(IMAGES);

        mockMvc.post().uri(URI).multipart().file(file()).param("alt", "جلو")
                .with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatus(201)
                .bodyJson().isStrictlyEqualTo("""
                        [{"file": "a.webp", "url": "/media/a.webp", "alt": "جلو"}]
                        """);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void addImage_altTextIsOptional() {
        given(adminProductImageService.addImage(3L, CONTENT, null)).willReturn(IMAGES);

        mockMvc.post().uri(URI).multipart().file(file()).with(csrf().asHeader()).session(adminSession())
                .assertThat().hasStatus(201);
        verify(adminProductImageService).addImage(3L, CONTENT, null);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void addImage_withoutAFile_returns400() {
        mockMvc.post().uri(URI).multipart().param("alt", "جلو").with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.code").isEqualTo("REQUEST_ERROR");
        verifyNoInteractions(adminProductImageService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void addImage_rejectedImages_haveTheStatusAndCodeOfTheirProblem() {
        Map<Problem, Map.Entry<Integer, String>> expected = Map.of(
                Problem.EMPTY, Map.entry(400, "INVALID_IMAGE"),
                Problem.CORRUPT, Map.entry(400, "INVALID_IMAGE"),
                Problem.DIMENSIONS_TOO_LARGE, Map.entry(400, "INVALID_IMAGE"),
                Problem.TOO_LARGE, Map.entry(413, "IMAGE_TOO_LARGE"),
                Problem.UNSUPPORTED_TYPE, Map.entry(415, "UNSUPPORTED_IMAGE_TYPE"));

        for (Problem problem : Problem.values()) {
            String message = "What is wrong: " + problem;
            doThrow(new InvalidImageException(problem, message))
                    .when(adminProductImageService).addImage(anyLong(), any(), any());

            var json = mockMvc.post().uri(URI).multipart().file(file())
                    .with(csrf().asHeader()).session(adminSession())
                    .assertThat()
                    .hasStatus(expected.get(problem).getKey())
                    .bodyJson();
            json.extractingPath("$.code").isEqualTo(expected.get(problem).getValue());
            json.extractingPath("$.message").isEqualTo(message);
        }
    }

    // A full disk, for example. The message must not reveal where files are stored.
    @Test
    @WithMockUser(roles = "ADMIN")
    void addImage_whenTheFileCannotBeStored_returns500_withoutDetails() {
        given(adminProductImageService.addImage(anyLong(), any(), any()))
                .willThrow(new UncheckedIOException("Could not store image", new IOException("/app/media/a.webp")));

        var json = mockMvc.post().uri(URI).multipart().file(file()).with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatus(500)
                .bodyJson();
        json.extractingPath("$.code").isEqualTo("INTERNAL_ERROR");
        json.extractingPath("$.message").isEqualTo("An unexpected error occurred.");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void addImage_toAProductWithEightImages_returns409() {
        given(adminProductImageService.addImage(anyLong(), any(), any()))
                .willThrow(new ConflictException("A product can have at most 8 images."));

        mockMvc.post().uri(URI).multipart().file(file()).with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void removeImage_passesTheFileNameWithItsExtension() {
        given(adminProductImageService.removeImage(3L, "b.webp")).willReturn(IMAGES);

        mockMvc.delete().uri(URI + "/b.webp").with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$[*].file").asArray().containsExactly("a.webp");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void removeImage_unknownFile_returns404() {
        given(adminProductImageService.removeImage(3L, "b.webp"))
                .willThrow(new NotFoundException("Image not found: b.webp"));

        mockMvc.delete().uri(URI + "/b.webp").with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatus(404)
                .bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void replaceImages_passesTheOrderAndAltTexts() {
        ProductImagesRequest request = new ProductImagesRequest(List.of(
                new ProductImagesRequest.Image("b.webp", null), new ProductImagesRequest.Image("a.webp", "جلو")));
        given(adminProductImageService.replaceImages(3L, request)).willReturn(IMAGES);

        mockMvc.put().uri(URI).with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"images\": [{\"file\": \"b.webp\"}, {\"file\": \"a.webp\", \"alt\": \"جلو\"}]}")
                .assertThat().hasStatusOk();
        verify(adminProductImageService).replaceImages(3L, request);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void replaceImages_invalidBodies_return400_withoutCallingTheService() {
        for (String body : List.of("{}", "{\"images\": null}", "{\"images\": [null]}",
                "{\"images\": [{\"alt\": \"x\"}]}", "{\"images\": [{\"file\": \" \"}]}")) {
            mockMvc.put().uri(URI).with(csrf().asHeader()).session(adminSession())
                    .contentType(MediaType.APPLICATION_JSON).content(body)
                    .assertThat()
                    .as(body)
                    .hasStatus(400)
                    .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_ERROR");
        }
        verifyNoInteractions(adminProductImageService);
    }
}
