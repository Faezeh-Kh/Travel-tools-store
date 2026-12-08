package com.store.traveltools.product.dto;

import java.util.LinkedHashMap;
import java.util.Map;

// Rules shared by product specifications and variant attributes: free-form name/value pairs shown to customers.
public final class KeyValueEntries {

    // No whitespace at either end. Keys are checked rather than trimmed: trimming could turn two keys into the same
    // one (" weight" and "weight") and silently drop one of the values.
    public static final String KEY_PATTERN = "^(?s)\\S(.*\\S)?$";
    public static final String KEY_MESSAGE = "Must not start or end with whitespace.";

    private KeyValueEntries() {
    }

    // Trims the values, keeps the keys as sent, and keeps the order; missing entries mean none.
    public static Map<String, String> trimValues(Map<String, String> entries) {
        Map<String, String> trimmed = new LinkedHashMap<>();
        if (entries != null) {
            entries.forEach((key, value) -> trimmed.put(key, value == null ? null : value.strip()));
        }
        return trimmed;
    }
}
