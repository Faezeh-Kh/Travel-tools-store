package com.store.traveltools.common;

import java.util.Locale;

// The format of the slugs in storefront addresses (categories and products): lowercase ASCII letters and digits in
// words separated by single hyphens, e.g. "camping-lamps".
public final class Slugs {

    public static final String PATTERN = "^[a-z0-9]+(-[a-z0-9]+)*$";
    public static final String MESSAGE =
            "Slug must be lowercase letters and digits, in words separated by single hyphens.";

    private Slugs() {
    }

    // Applied before validation, so " Camping-Lamps " is accepted as "camping-lamps".
    public static String normalize(String slug) {
        return slug == null ? null : slug.strip().toLowerCase(Locale.ROOT);
    }
}
