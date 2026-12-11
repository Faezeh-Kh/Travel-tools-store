package com.store.traveltools.category;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.store.traveltools.admin.AdminUserDetailsService;
import com.store.traveltools.category.dto.AdminCategoryResponse;
import com.store.traveltools.category.dto.CategoryRequest;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.InvalidImageException;
import com.store.traveltools.media.InvalidImageException.Problem;
import com.store.traveltools.security.AdminSessionVersionFilter;
import com.store.traveltools.security.SecurityConfig;

// The HTTP contract of the admin category endpoints. @WithMockUser plus adminSession() stand in for a logged-in
// admin whose session is still current, and csrf() for a valid CSRF token; the real login flow is covered by
// AdminAuthenticationIntegrationTest.
@Import(SecurityConfig.class)
@WebMvcTest(AdminCategoryController.class)
class AdminCategoryControllerTest {

    @Autowired
    private MockMvcTester mockMvc;

    @MockitoBean
    private AdminCategoryService adminCategoryService;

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

    private static String body(String name, String slug, String description) {
        return "{\"name\": \"%s\", \"slug\": \"%s\", \"description\": \"%s\"}".formatted(name, slug, description);
    }

    private static AdminCategoryResponse category(long id, String slug, boolean active) {
        return new AdminCategoryResponse(id, "Name " + slug, slug, "Description.", null, active);
    }

    @Test
    void anonymousCaller_isRejectedWith401() {
        mockMvc.get().uri("/api/admin/categories")
                .assertThat()
                .hasStatus(401)
                .bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
        verifyNoInteractions(adminCategoryService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void listCategories_includesTheActiveFlag() {
        given(adminCategoryService.listCategories())
                .willReturn(List.of(category(1, "lamps", true), category(2, "old-stuff", false)));

        mockMvc.get().uri("/api/admin/categories").session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("""
                        [{"id": 1, "slug": "lamps", "active": true}, {"id": 2, "slug": "old-stuff", "active": false}]
                        """);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createCategory_returns201WithLocation_andPassesTheNormalizedRequest() {
        given(adminCategoryService.createCategory(any())).willReturn(category(7, "camping-lamps", true));

        var result = mockMvc.post().uri("/api/admin/categories").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("  چراغ‌ها ", " Camping-Lamps ", " Lamps. "))
                .exchange();

        result.assertThat().hasStatus(201).bodyJson().extractingPath("$.slug").isEqualTo("camping-lamps");
        result.assertThat().headers().hasValue(HttpHeaders.LOCATION, "/api/admin/categories/7");
        verify(adminCategoryService).createCategory(new CategoryRequest("چراغ‌ها", "camping-lamps", "Lamps."));
    }

    // Each body breaks exactly one rule; the error must name that field.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createCategory_invalidFields_returnTheFieldError_withoutCallingTheService() {
        Map<String, String> invalidBodies = Map.of(
                body(" ", "lamps", "Lamps."), "name",
                body("x".repeat(101), "lamps", "Lamps."), "name",
                body("Lamps", "two--hyphens", "Lamps."), "slug",
                body("Lamps", "no spaces", "Lamps."), "slug",
                body("Lamps", "-leading-hyphen", "Lamps."), "slug",
                body("Lamps", "a".repeat(121), "Lamps."), "slug",
                "{\"name\": \"Lamps\", \"description\": \"Lamps.\"}", "slug",
                body("Lamps", "lamps", " "), "description",
                body("Lamps", "lamps", "x".repeat(501)), "description");

        invalidBodies.forEach((invalid, field) ->
                mockMvc.post().uri("/api/admin/categories").with(csrf().asHeader()).session(adminSession())
                        .contentType(MediaType.APPLICATION_JSON).content(invalid)
                        .assertThat()
                        .hasStatus(400)
                        .bodyJson().extractingPath("$.fieldErrors[*].field").asArray().containsExactly(field));
        verifyNoInteractions(adminCategoryService);
    }

    // The longest values the columns hold are accepted.
    @Test
    @WithMockUser(roles = "ADMIN")
    void createCategory_atTheLengthLimits_isAccepted() {
        given(adminCategoryService.createCategory(any())).willReturn(category(7, "lamps", true));
        CategoryRequest longest = new CategoryRequest("x".repeat(100), "a".repeat(120), "x".repeat(500));

        mockMvc.post().uri("/api/admin/categories").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(longest.name(), longest.slug(), longest.description()))
                .assertThat()
                .hasStatus(201);
        verify(adminCategoryService).createCategory(longest);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createCategory_takenNameOrSlug_returns409() {
        given(adminCategoryService.createCategory(any()))
                .willThrow(new ConflictException("Another category already uses the slug lamps."));

        mockMvc.post().uri("/api/admin/categories").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(body("Lamps", "lamps", "Lamps."))
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void createCategory_withoutCsrfToken_isRejected() {
        mockMvc.post().uri("/api/admin/categories").session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(body("Lamps", "lamps", "Lamps."))
                .assertThat()
                .hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("CSRF_INVALID");
        verifyNoInteractions(adminCategoryService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateCategory_passesTheIdAndRequest() {
        given(adminCategoryService.updateCategory(eq(3L), any())).willReturn(category(3, "lamps", true));

        mockMvc.put().uri("/api/admin/categories/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(body("Lamps", "lamps", "Lamps."))
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.id").isEqualTo(3);
        verify(adminCategoryService).updateCategory(3L, new CategoryRequest("Lamps", "lamps", "Lamps."));
    }

    // Same request type and rules as create; one representative case shows PUT validates too.
    @Test
    @WithMockUser(roles = "ADMIN")
    void updateCategory_invalidSlug_isRejectedBeforeTheService() {
        mockMvc.put().uri("/api/admin/categories/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content(body("Lamps", "Not A Slug!", "Lamps."))
                .assertThat()
                .hasStatus(400)
                .bodyJson().extractingPath("$.fieldErrors[*].field").asArray().containsExactly("slug");
        verifyNoInteractions(adminCategoryService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getCategory_returnsItEvenWhenInactive() {
        given(adminCategoryService.getCategory(3L)).willReturn(category(3, "old-stuff", false));

        mockMvc.get().uri("/api/admin/categories/3").session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("{\"id\": 3, \"slug\": \"old-stuff\", \"active\": false}");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void getCategory_unknownId_returns404() {
        given(adminCategoryService.getCategory(99L)).willThrow(new NotFoundException("Category not found: 99"));

        mockMvc.get().uri("/api/admin/categories/99").session(adminSession())
                .assertThat()
                .hasStatus(404)
                .bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateCategoryStatus_passesTheIdAndFlag_andReturnsTheCategory() {
        given(adminCategoryService.setActive(3L, false)).willReturn(category(3, "lamps", false));

        mockMvc.patch().uri("/api/admin/categories/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\": false}")
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.active").isEqualTo(false);
        verify(adminCategoryService).setActive(3L, false);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateCategoryStatus_deactivatingWithActiveProducts_returns409() {
        given(adminCategoryService.setActive(3L, false))
                .willThrow(new ConflictException("Deactivate or move this category's active products first."));

        mockMvc.patch().uri("/api/admin/categories/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\": false}")
                .assertThat()
                .hasStatus(409)
                .bodyJson().extractingPath("$.message")
                .isEqualTo("Deactivate or move this category's active products first.");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void updateCategoryStatus_withoutActive_returns400() {
        mockMvc.patch().uri("/api/admin/categories/3").with(csrf().asHeader()).session(adminSession())
                .contentType(MediaType.APPLICATION_JSON).content("{}")
                .assertThat()
                .hasStatus(400);
        verifyNoInteractions(adminCategoryService);
    }

    private static MockMultipartFile imageFile() {
        return new MockMultipartFile("file", "photo.jpg", "image/jpeg", new byte[] {1, 2, 3});
    }

    @Test
    void imageEndpoints_rejectAnonymousCallers() {
        mockMvc.put().uri("/api/admin/categories/3/image").multipart().file(imageFile()).with(csrf().asHeader())
                .assertThat().hasStatus(401);
        mockMvc.delete().uri("/api/admin/categories/3/image").with(csrf().asHeader())
                .assertThat().hasStatus(401);
        verifyNoInteractions(adminCategoryService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void imageEndpoints_requireACsrfToken() {
        mockMvc.put().uri("/api/admin/categories/3/image").multipart().file(imageFile()).session(adminSession())
                .assertThat().hasStatus(403);
        mockMvc.delete().uri("/api/admin/categories/3/image").session(adminSession())
                .assertThat().hasStatus(403);
        verifyNoInteractions(adminCategoryService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void setCategoryImage_passesTheContent_andReturnsTheCategory() {
        given(adminCategoryService.setImage(3L, new byte[] {1, 2, 3}))
                .willReturn(new AdminCategoryResponse(3L, "Lamps", "lamps", "Lamps.", "/media/a.webp", true));

        mockMvc.put().uri("/api/admin/categories/3/image").multipart().file(imageFile())
                .with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.imageUrl").isEqualTo("/media/a.webp");
    }

    // How each problem maps to a status is covered by AdminProductImageControllerTest; this shows it applies here.
    @Test
    @WithMockUser(roles = "ADMIN")
    void setCategoryImage_unsupportedFormat_returns415() {
        given(adminCategoryService.setImage(eq(3L), any()))
                .willThrow(new InvalidImageException(Problem.UNSUPPORTED_TYPE, "Only JPEG, PNG and WebP."));

        mockMvc.put().uri("/api/admin/categories/3/image").multipart().file(imageFile())
                .with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatus(415)
                .bodyJson().extractingPath("$.code").isEqualTo("UNSUPPORTED_IMAGE_TYPE");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void removeCategoryImage_returnsTheCategoryWithoutAnImage() {
        given(adminCategoryService.removeImage(3L)).willReturn(category(3, "lamps", true));

        mockMvc.delete().uri("/api/admin/categories/3/image").with(csrf().asHeader()).session(adminSession())
                .assertThat()
                .hasStatusOk()
                .bodyJson().extractingPath("$.imageUrl").isNull();
    }
}
