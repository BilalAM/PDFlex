package io.github.pdfx.render;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

/** Thread-safe LRU cache bounded by an estimated byte size. */
public final class LruCache<K, V> {

    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(256, 0.75f, true);
    private final ToLongFunction<V> sizer;
    private long budget;
    private long used;

    public LruCache(long budgetBytes, ToLongFunction<V> sizer) {
        this.budget = budgetBytes;
        this.sizer = sizer;
    }

    public synchronized V get(K key) {
        return map.get(key);
    }

    public synchronized void put(K key, V value) {
        V old = map.put(key, value);
        if (old != null) {
            used -= sizer.applyAsLong(old);
        }
        used += sizer.applyAsLong(value);
        trim();
    }

    public synchronized void removeIf(Predicate<K> predicate) {
        Iterator<Map.Entry<K, V>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<K, V> e = it.next();
            if (predicate.test(e.getKey())) {
                used -= sizer.applyAsLong(e.getValue());
                it.remove();
            }
        }
    }

    public synchronized void clear() {
        map.clear();
        used = 0;
    }

    public synchronized void setBudget(long budgetBytes) {
        this.budget = budgetBytes;
        trim();
    }

    public synchronized long usedBytes() {
        return used;
    }

    public synchronized int size() {
        return map.size();
    }

    private void trim() {
        Iterator<Map.Entry<K, V>> it = map.entrySet().iterator();
        while (used > budget && it.hasNext()) {
            Map.Entry<K, V> e = it.next();
            used -= sizer.applyAsLong(e.getValue());
            it.remove();
        }
    }
}
