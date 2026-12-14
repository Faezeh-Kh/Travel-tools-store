package com.store.traveltools.media;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

// Serves stored images at GET /media/{file} with Spring MVC's resource handling, which streams the file, sets its
// Content-Type from the extension, answers conditional requests, and refuses paths that would leave the
// directory (../, encoded variants). Spring Security, which every request passes, adds X-Content-Type-Options:
// nosniff. The URLs are public - storefront pages show these images - and /media is outside /api/admin.
//
// Only names with an image extension are served, directly in the directory: anything else that ends up there (a
// temporary file, a backup) stays private.
//
// A file's name never changes its content (a new upload gets a new name), so browsers and proxies may keep it for
// a year without asking again.
//
// app.media.extra-locations adds read-only directories to look in after app.media.dir; the dev profile uses it
// for the committed development catalog's images (backend/dev-media).
@Configuration
public class MediaWebConfig implements WebMvcConfigurer {

    private final Path directory;
    private final List<String> extraLocations;

    public MediaWebConfig(@Value("${app.media.dir}") Path directory,
            @Value("${app.media.extra-locations:}") List<String> extraLocations) {
        this.directory = directory;
        this.extraLocations = extraLocations;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        List<String> locations = new ArrayList<>();
        locations.add(asDirectoryLocation(directory.toAbsolutePath().normalize().toUri().toString()));
        extraLocations.stream().filter(location -> !location.isBlank())
                .map(location -> asDirectoryLocation(location.strip()))
                .forEach(locations::add);
        registry.addResourceHandler("/media/*.jpg", "/media/*.jpeg", "/media/*.png", "/media/*.webp")
                .addResourceLocations(locations.toArray(String[]::new))
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
    }

    // Spring only treats a location as a directory when it ends with "/"; Path.toUri() adds it only for a
    // directory that already exists.
    private static String asDirectoryLocation(String location) {
        return location.endsWith("/") ? location : location + "/";
    }
}
