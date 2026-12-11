package com.store.traveltools.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.convert.ConversionService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

// app.media.extra-locations, which the dev profile uses for the development catalog's images. Only MediaWebConfig
// and Spring MVC, since no other part of the application is involved.
@SpringJUnitWebConfig
class MediaWebConfigTest {

    @Configuration
    @EnableWebMvc
    @Import(MediaWebConfig.class)
    static class Config {

        // What splits the comma-separated list of locations in a Spring Boot application.
        @Bean
        static ConversionService conversionService() {
            return ApplicationConversionService.getSharedInstance();
        }
    }

    @TempDir
    private static Path temp;

    private MockMvcTester mockMvc;

    @DynamicPropertySource
    static void locations(DynamicPropertyRegistry registry) {
        registry.add("app.media.dir", () -> temp.resolve("uploads").toString());
        // As in application-dev.properties: several locations, one of which doesn't exist.
        registry.add("app.media.extra-locations", () -> temp.resolve("first").toUri() + "," + temp.resolve("missing")
                .toUri() + "," + temp.resolve("second").toUri());
    }

    @BeforeEach
    void createMockMvc(WebApplicationContext context) {
        mockMvc = MockMvcTester.from(context);
    }

    private static void write(String file, String content) throws IOException {
        Path path = temp.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    @Test
    void everyLocationIsServed_andAnUploadWinsOverAnExtraFileOfTheSameName() throws IOException {
        write("uploads/uploaded.webp", "uploaded");
        write("first/seeded.webp", "first");
        write("second/category.webp", "second");
        write("uploads/both.webp", "the upload");
        write("first/both.webp", "the extra file");

        assertThat(mockMvc.get().uri("/media/uploaded.webp")).hasStatusOk().hasBodyTextEqualTo("uploaded");
        assertThat(mockMvc.get().uri("/media/seeded.webp")).hasStatusOk().hasBodyTextEqualTo("first");
        assertThat(mockMvc.get().uri("/media/category.webp")).hasStatusOk().hasBodyTextEqualTo("second");
        assertThat(mockMvc.get().uri("/media/both.webp")).hasStatusOk().hasBodyTextEqualTo("the upload");
    }
}
