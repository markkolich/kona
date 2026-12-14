/*
 * Copyright (c) 2026 Mark S. Kolich
 * https://mark.koli.ch
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 */

package kona.util;

import com.google.common.collect.Maps;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.function.Function;

/**
 * A map of at most {@code maxSize} entries that drops the least recently used one to make room,
 * as a {@code LinkedHashMap} in access order with a {@code removeEldestEntry} would. Reading an
 * entry ({@link #get}, {@link #computeIfAbsent}) or putting one makes it the most recently used;
 * iterating its views doesn't, and they list the least recently used first. Values can't be null.
 * Not thread safe.
 */
public final class LruMap<K, V> {

    /**
     * In insertion order, each entry put back at the end when it's used: the least recently used
     * first.
     */
    private final SequencedMap<K, V> entries_;
    private final int maxSize_;

    private long evicted_;

    public LruMap(
            final int maxSize) {
        entries_ = Maps.newLinkedHashMap();

        maxSize_ = maxSize;
    }

    /**
     * The value for {@code key}, now the most recently used, or null.
     */
    @Nullable
    public V get(
            final K key) {
        final V value = entries_.get(key);
        if (value != null) {
            entries_.putLast(key, value);
        }

        return value;
    }

    /**
     * Puts {@code value} for {@code key}, as the most recently used. A new key past
     * {@code maxSize} drops the least recently used entry.
     */
    public void put(
            final K key,
            final V value) {
        final boolean added = !entries_.containsKey(key);
        entries_.putLast(key, value);
        if (added && entries_.size() > maxSize_) {
            entries_.pollFirstEntry();
            evicted_++;
        }
    }

    /**
     * The value for {@code key}, now the most recently used, put first from {@code create} if
     * there's none.
     */
    public V computeIfAbsent(
            final K key,
            final Function<? super K, ? extends V> create) {
        final V value = get(key);
        if (value != null) {
            return value;
        }

        final V created = create.apply(key);
        put(key, created);

        return created;
    }

    @Nullable
    public V remove(
            final K key) {
        return entries_.remove(key);
    }

    public void clear() {
        entries_.clear();
    }

    public int size() {
        return entries_.size();
    }

    /**
     * How many entries were dropped to make room.
     */
    public long evicted() {
        return evicted_;
    }

    public Set<Map.Entry<K, V>> entrySet() {
        return Collections.unmodifiableSet(entries_.entrySet());
    }

    public Set<K> keySet() {
        return Collections.unmodifiableSet(entries_.keySet());
    }

    public Collection<V> values() {
        return Collections.unmodifiableCollection(entries_.values());
    }

}
