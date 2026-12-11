package com.store.traveltools.media;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// Turns a stored image file name into the URL clients load it from: app.media.url-prefix + "/" + name. The default
// prefix "/media" is relative to the site's own origin, which passes it on to the backend (the reverse proxy in
// production, a Next.js rewrite locally). A CDN later is a change of this setting only: the database - order
// snapshots included - holds names, never URLs.
@Component
public class MediaUrls {

    private final String prefix;

    public MediaUrls(@Value("${app.media.url-prefix}") String prefix) {
        this.prefix = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
    }

    public String url(String file) {
        return file == null ? null : prefix + "/" + file;
    }
}
