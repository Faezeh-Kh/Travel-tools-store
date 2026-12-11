package com.store.traveltools.media;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MediaUrlsTest {

    @Test
    void url_appendsTheFileNameToThePrefix_withOrWithoutATrailingSlash() {
        assertThat(new MediaUrls("/media").url("a.webp")).isEqualTo("/media/a.webp");
        assertThat(new MediaUrls("/media/").url("a.webp")).isEqualTo("/media/a.webp");
        assertThat(new MediaUrls("https://cdn.example.com/media").url("a.webp"))
                .isEqualTo("https://cdn.example.com/media/a.webp");
    }

    @Test
    void url_ofNoFile_isNull() {
        assertThat(new MediaUrls("/media").url(null)).isNull();
    }
}
