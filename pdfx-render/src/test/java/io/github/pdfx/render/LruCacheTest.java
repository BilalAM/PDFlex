package io.github.pdfx.render;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LruCacheTest {

    @Test
    void evictsLeastRecentlyUsedWhenOverBudget() {
        LruCache<String, byte[]> cache = new LruCache<>(100, v -> v.length);
        cache.put("a", new byte[40]);
        cache.put("b", new byte[40]);
        cache.get("a"); // a is now most recent
        cache.put("c", new byte[40]);
        assertThat(cache.get("b")).isNull();
        assertThat(cache.get("a")).isNotNull();
        assertThat(cache.get("c")).isNotNull();
        assertThat(cache.usedBytes()).isEqualTo(80);
        cache.removeIf(k -> k.equals("a"));
        assertThat(cache.usedBytes()).isEqualTo(40);
    }
}
