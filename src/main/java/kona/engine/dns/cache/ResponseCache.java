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

package kona.engine.dns.cache;

import com.google.common.collect.ImmutableList;
import kona.engine.dns.DnsWireException;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/**
 * Upstream answers, kept for as long as their TTLs say (as dnsmasq's cache does), so the same
 * question soon after is answered without asking again. Least recently used answers go first once
 * it holds {@code capacity}. Each answer is kept whole, as the upstream sent it, and served with
 * its TTLs counted down by the time it has been cached.
 *
 * <p>Only clean answers are cached: NOERROR with records, and, if {@code negative}, NXDOMAIN or
 * no records for the type, for their SOA's negative TTL (RFC 2308); never SERVFAIL, a truncated
 * answer, or one over {@link #MAX_CACHED_LENGTH}. TTLs are raised to {@code minTtlSeconds}
 * (dnsmasq's min-cache-ttl) and capped at {@code maxTtlSeconds}.
 *
 * <p>Times are the event loop's monotonic milliseconds. Confined to the event loop.
 */
public final class ResponseCache {

    /**
     * The largest answer kept, in bytes. Answers can be as big as a whole DNS message (64 KB, over
     * TCP), so a full cache of them could take {@code capacity} times that; answers this big are
     * rare and come over TCP anyway, so they're passed on but not kept.
     */
    public static final int MAX_CACHED_LENGTH = 4096;

    private static final long MILLIS_PER_SECOND = 1_000L;
    private static final float LOAD_FACTOR = 0.75f;

    private final int capacity_;
    private final long minTtlSeconds_;
    private final long maxTtlSeconds_;
    private final boolean negative_;
    private final Map<Key, Entry> entries_;

    private long hits_;
    private long misses_;
    private long stored_;
    private long evicted_;

    /**
     * What an answer is cached under: the question, and what the client asked for that changes the
     * answer (an EDNS OPT record in it, DNSSEC records, unchecked answers).
     *
     * @param name lower case, without the trailing dot
     * @param type its record type
     * @param dnsClass its class
     * @param edns whether the query had an OPT record, so the answer has one too
     * @param dnssecOk the DO bit: DNSSEC records wanted
     * @param checkingDisabled the CD bit: answers that failed DNSSEC validation wanted too
     */
    public record Key(
            String name,
            int type,
            int dnsClass,
            boolean edns,
            boolean dnssecOk,
            boolean checkingDisabled) {

    }

    /**
     * A cached answer, as {@link #save} gives it for {@link #restore} after a restart.
     *
     * @param key what it answers
     * @param message the answer as cached, its TTLs as they were stored
     * @param ageMillis how long it had been cached
     * @param remainingMillis how long it had left
     */
    public record Saved(
            Key key,
            byte[] message,
            long ageMillis,
            long remainingMillis) {

    }

    /**
     * Counts since startup.
     *
     * @param size answers held now
     * @param capacity the most it holds
     * @param hits questions answered from it
     * @param misses questions that had to go upstream
     * @param stored answers it took
     * @param evicted answers dropped to make room before they expired
     */
    public record Stats(
            int size,
            int capacity,
            long hits,
            long misses,
            long stored,
            long evicted) {

    }

    private record Entry(
            Message message,
            long storedMillis,
            long expiresMillis) {

    }

    public ResponseCache(
            final int capacity,
            final long minTtlSeconds,
            final long maxTtlSeconds,
            final boolean negative) {
        capacity_ = capacity;
        minTtlSeconds_ = minTtlSeconds;
        maxTtlSeconds_ = maxTtlSeconds;
        negative_ = negative;
        entries_ = new LinkedHashMap<>(16, LOAD_FACTOR, true) {
            @Override
            protected boolean removeEldestEntry(
                    final Map.Entry<Key, ResponseCache.Entry> eldest) {
                final boolean full = size() > capacity_;
                if (full) {
                    evicted_++;
                }
                return full;
            }
        };
    }

    /**
     * The answer cached for {@code key}, its TTLs counted down to now, or null.
     */
    public Message get(
            final Key key,
            final long now) {
        final Message message = peek(key, now);
        if (message == null) {
            misses_++;
            return null;
        }
        hits_++;
        return message;
    }

    /**
     * As {@link #get}, without counting a hit or a miss: what the lookup page shows.
     */
    public Message peek(
            final Key key,
            final long now) {
        final Entry entry = entries_.get(key);
        if (entry == null) {
            return null;
        }
        if (now >= entry.expiresMillis()) {
            entries_.remove(key);
            return null;
        }
        final long age = (now - entry.storedMillis()) / MILLIS_PER_SECOND;
        return age == 0 ? entry.message() : entry.message().withTtls(ttl -> ttl - age);
    }

    /**
     * Caches {@code response} under {@code key} if it may be cached.
     *
     * @return whether it was
     */
    public boolean put(
            final Key key,
            final Message response,
            final long now) {
        if (capacity_ <= 0 || response.isTruncated() || response.length() > MAX_CACHED_LENGTH) {
            return false;
        }
        final OptionalLong lifetime;
        final Message stored;
        if (response.rcode() == Rcodes.NOERROR && response.answerCount() > 0) {
            stored = response.withTtls(this::clamp);
            lifetime = stored.minTtl();
        } else if (negative_ && (response.rcode() == Rcodes.NXDOMAIN || response.rcode() == Rcodes.NOERROR)) {
            final OptionalLong negativeTtl = response.negativeTtl();
            if (negativeTtl.isEmpty()) {
                return false;
            }
            final long ttl = Math.min(negativeTtl.getAsLong(), maxTtlSeconds_);
            stored = response.withTtls(t -> Math.min(t, ttl));
            lifetime = OptionalLong.of(ttl);
        } else {
            return false;
        }
        if (lifetime.isEmpty() || lifetime.getAsLong() <= 0L) {
            return false;
        }
        entries_.put(key, new Entry(stored.withId(0), now, now + lifetime.getAsLong() * MILLIS_PER_SECOND));
        stored_++;
        return true;
    }

    /**
     * Every answer not yet expired, least recently used first.
     */
    public List<Saved> save(
            final long now) {
        final ImmutableList.Builder<Saved> saved = ImmutableList.builderWithExpectedSize(entries_.size());
        // Iterating doesn't reorder an access-ordered map; get() would.
        for (final Map.Entry<Key, Entry> e : entries_.entrySet()) {
            final Entry entry = e.getValue();
            if (now < entry.expiresMillis()) {
                saved.add(new Saved(e.getKey(), entry.message().toBytes(), now - entry.storedMillis(),
                        entry.expiresMillis() - now));
            }
        }
        return saved.build();
    }

    /**
     * Puts back what {@link #save} gave, Kona having been down {@code downMillis} since: each answer
     * that much older, and gone if it has since expired.
     *
     * @return how many answers were put back
     */
    public int restore(
            final List<Saved> saved,
            final long now,
            final long downMillis) {
        int restored = 0;
        for (final Saved s : saved) {
            final long remaining = s.remainingMillis() - downMillis;
            if (remaining <= 0L || capacity_ <= 0) {
                continue;
            }
            try {
                entries_.put(s.key(), new Entry(Message.parse(s.message()), now - s.ageMillis() - downMillis,
                        now + remaining));
                restored++;
            } catch (final DnsWireException e) {
                // Not an answer Kona can read: left out.
            }
        }
        return restored;
    }

    public void clear() {
        entries_.clear();
    }

    public Stats stats() {
        return new Stats(entries_.size(), capacity_, hits_, misses_, stored_, evicted_);
    }

    private long clamp(
            final long ttl) {
        return Math.min(maxTtlSeconds_, Math.max(minTtlSeconds_, ttl));
    }

}
