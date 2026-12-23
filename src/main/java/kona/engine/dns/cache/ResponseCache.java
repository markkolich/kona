/*
 * Copyright (c) 2027 Mark S. Kolich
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
import kona.util.LruMap;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Upstream answers, kept for as long as their TTLs say (as dnsmasq's cache does), so the same
 * question soon after is answered without asking again. Least recently used answers go first once
 * it holds {@code capacity}. Each answer is kept whole, as the upstream sent it but for its EDNS
 * OPT record, which describes the upstream's EDNS rather than the answer: one copy serves clients
 * with EDNS and without, the resolver adding an OPT record of its own for those that sent one. It
 * is served with its TTLs counted down by the time it has been cached.
 *
 * <p>Only clean answers are cached: NOERROR with records, and, if {@code negative}, NXDOMAIN or
 * no records for the type, for their SOA's negative TTL (RFC 2308); never SERVFAIL, a truncated
 * answer, or one over {@link #MAX_CACHED_LENGTH}. TTLs are raised to {@code minTtlSeconds}
 * (dnsmasq's min-cache-ttl) and capped at {@code maxTtlSeconds}. A negative answer's are raised
 * apart, as their SOAs often allow a minute or less: a "no records" answer's to
 * {@code noRecordsMinTtlSeconds} (names with no record of a type, HTTPS say, are asked about all
 * the time), a "not found" one's to {@code notFoundMinTtlSeconds} (a name that doesn't exist at
 * all, which is riskier to keep: one just created stays missing until then). A "no records" answer
 * to an AAAA or HTTPS question with no SOA, which says nothing of how long to keep it, is kept only
 * with {@code noRecordsWithoutSoaTtlSeconds}, as if its SOA said that (dnsmasq's neg-ttl, but for
 * only those types): how NextDNS answers a name it blocks when asked for those, again and again.
 * Of any other type it isn't kept. {@link CachePolicy} decides.
 *
 * <p>With {@code staleMillis}, an answer is kept that long past its expiry, to be served while
 * upstream fails (RFC 8767's serve-stale): only after a question for it fails, every TTL
 * {@link #STALE_TTL_SECONDS}; or, with {@code serveExpired}, whenever it's asked for, while the
 * resolver refreshes it from upstream ({@link #expired}). With {@code prefetch}, an answer asked
 * for in the last tenth of its life is refreshed once ahead of time ({@link #takePrefetch}), so
 * names in use rarely wait on upstream.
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

    /**
     * The TTL of every record in a stale answer, as RFC 8767 recommends: short, so a client asks
     * again soon, when upstream may be back.
     */
    public static final long STALE_TTL_SECONDS = 30L;

    /**
     * How long after a question failed its stale answer is served at once, without asking upstream
     * again (RFC 8767's failure recheck timer): while upstream is down, a client waits out the
     * upstream timeout for a name at most once in this long.
     */
    public static final long FAILURE_RECHECK_MILLIS = 30_000L;

    /**
     * An answer asked for in the last 1/{@code PREFETCH_DIVISOR} of its life is refreshed ahead
     * of time, as unbound's prefetch does.
     */
    private static final long PREFETCH_DIVISOR = 10L;

    private static final long MILLIS_PER_SECOND = 1_000L;

    private final int capacity_;
    private final CachePolicy policy_;
    private final long staleMillis_;
    private final boolean serveExpired_;
    private final boolean prefetch_;
    private final LruMap<Key, CacheEntry> entries_;

    private long hits_;
    private long misses_;
    private long stored_;

    /**
     * What an answer is cached under: the question, and what the client asked for that changes the
     * answer (DNSSEC records, unchecked answers). Whether the query had an EDNS OPT record doesn't:
     * the answer is kept without one, and the resolver gives one to the clients that sent one.
     *
     * <p>{@code name}: lower case, without the trailing dot. {@code type}: its record type.
     * {@code dnsClass}: its class. {@code dnssecOk}: the DO bit: DNSSEC records wanted.
     * {@code checkingDisabled}: the CD bit: answers that failed DNSSEC validation wanted too.
     */
    public record Key(
            String name,
            int type,
            int dnsClass,
            boolean dnssecOk,
            boolean checkingDisabled) {

        public Key {
            checkNotNull(name, "Name cannot be null.");
        }

    }

    /**
     * A cached answer, as {@link #save} gives it for {@link #restore} after a restart.
     *
     * <p>{@code key}: what it answers. {@code message}: the answer as cached, its TTLs as they were
     * stored. {@code ageMillis}: how long it had been cached. {@code remainingMillis}: how long it
     * had left: negative once it has expired, kept to be served stale.
     */
    public record Saved(
            Key key,
            byte[] message,
            long ageMillis,
            long remainingMillis) {

        public Saved {
            checkNotNull(key, "Key cannot be null.");
            checkNotNull(message, "Message cannot be null.");
        }

    }

    /**
     * A cached answer as the cache page lists it.
     *
     * <p>{@code key}: what it answers. {@code message}: the answer as cached, its TTLs as they were
     * stored. {@code storedMillis}: when it was stored. {@code expiresMillis}: when it expires, or
     * expired if it's kept to be served stale. {@code prefetched}: whether a refresh ahead of its
     * expiry has been sent.
     */
    public record Listed(
            Key key,
            Message message,
            long storedMillis,
            long expiresMillis,
            boolean prefetched) {

        public Listed {
            checkNotNull(key, "Key cannot be null.");
            checkNotNull(message, "Message cannot be null.");
        }

    }

    /**
     * A cache.
     *
     * <p>{@code capacity}: the most answers it holds; 0 for none. {@code minTtlSeconds}: answers
     * are kept at least this long. {@code maxTtlSeconds}: and at most this long. {@code negative}:
     * whether "not found" answers are kept. {@code noRecordsMinTtlSeconds}: "no records" answers
     * (NOERROR, none of the type) are kept at least this long, whatever their SOA says, at most
     * {@code maxTtlSeconds}; 0 for as it says. {@code notFoundMinTtlSeconds}: and "not found"
     * answers (NXDOMAIN) this long. {@code noRecordsWithoutSoaTtlSeconds}: how long a "no records"
     * answer to an AAAA or HTTPS question with no SOA is kept, as if its SOA said so; 0 for not at
     * all. {@code staleMillis}: how long past its expiry an answer is kept to be served stale; 0
     * for never. {@code serveExpired}: whether an expired answer still kept is served whenever it's
     * asked for, while it's refreshed, rather than only when upstream fails. {@code prefetch}:
     * whether answers in use are refreshed ahead of their expiry.
     */
    public ResponseCache(
            final int capacity,
            final long minTtlSeconds,
            final long maxTtlSeconds,
            final boolean negative,
            final long noRecordsMinTtlSeconds,
            final long notFoundMinTtlSeconds,
            final long noRecordsWithoutSoaTtlSeconds,
            final long staleMillis,
            final boolean serveExpired,
            final boolean prefetch) {
        capacity_ = capacity;
        policy_ = new CachePolicy(minTtlSeconds, maxTtlSeconds, negative, noRecordsMinTtlSeconds,
                notFoundMinTtlSeconds, noRecordsWithoutSoaTtlSeconds);
        staleMillis_ = Math.max(0L, staleMillis);
        serveExpired_ = serveExpired;
        prefetch_ = prefetch;
        // Least recently used first: past capacity, the answer used longest ago goes.
        entries_ = new LruMap<>(capacity);
    }

    /**
     * The answer cached for {@code key}, its TTLs counted down to now, or null.
     */
    @Nullable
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
    @Nullable
    public Message peek(
            final Key key,
            final long now) {
        final CacheEntry entry = entries_.get(key);
        if (entry == null) {
            return null;
        }

        if (now >= entry.expiresMillis()) {
            // Kept to be served stale, until that's over too.
            if (now >= entry.expiresMillis() + staleMillis_) {
                entries_.remove(key);
            }

            return null;
        }

        final long age = (now - entry.storedMillis()) / MILLIS_PER_SECOND;
        return age == 0 ? entry.message() : entry.message().withTtls(ttl -> ttl - age);
    }

    /**
     * The expired answer for {@code key}, if it's still kept to be served stale: every TTL
     * {@link #STALE_TTL_SECONDS}. Null for an answer that hasn't expired, or expired too long ago.
     */
    @Nullable
    public Message stale(
            final Key key,
            final long now) {
        final CacheEntry entry = staleEntry(key, now);
        return entry == null ? null : entry.message().withTtls(ttl -> STALE_TTL_SECONDS);
    }

    /**
     * As {@link #stale}, but only within {@link #FAILURE_RECHECK_MILLIS} of a question for it
     * failing ({@link #failed}): an answer to give at once, without asking upstream again.
     */
    @Nullable
    public Message staleAfterFailure(
            final Key key,
            final long now) {
        final CacheEntry entry = staleEntry(key, now);
        if (entry == null || entry.failedMillis() == Long.MIN_VALUE
                || now - entry.failedMillis() >= FAILURE_RECHECK_MILLIS) {
            return null;
        }

        return entry.message().withTtls(ttl -> STALE_TTL_SECONDS);
    }

    /**
     * With {@code serveExpired}, the expired answer for {@code key}, if it's still kept: to serve
     * at once, every TTL {@link #STALE_TTL_SECONDS}, while the resolver refreshes it from
     * upstream. Null without {@code serveExpired}, as {@link #stale} is otherwise.
     */
    @Nullable
    public Message expired(
            final Key key,
            final long now) {
        return serveExpired_ ? stale(key, now) : null;
    }

    /**
     * Whether an expired answer for {@code key} is kept to be served stale, without counting a hit
     * or a miss: what the lookup page shows. Like {@link #peek}, it marks the answer recently used.
     */
    public boolean hasStale(
            final Key key,
            final long now) {
        final CacheEntry entry = entries_.get(key);
        return entry != null && now >= entry.expiresMillis() && now < entry.expiresMillis() + staleMillis_;
    }

    /**
     * A question for {@code key} failed upstream: for {@link #FAILURE_RECHECK_MILLIS}, its stale
     * answer, if it has one, is given at once ({@link #staleAfterFailure}).
     */
    public void failed(
            final Key key,
            final long now) {
        final CacheEntry entry = staleEntry(key, now);
        if (entry != null) {
            entries_.put(key, new CacheEntry(entry.message(), entry.storedMillis(), entry.expiresMillis(), now,
                    entry.prefetched()));
        }
    }

    /**
     * Whether the answer for {@code key}, just asked for, should be refreshed ahead of time: it's in
     * the last tenth of its life and hasn't been refreshed yet. True only once per answer cached.
     */
    public boolean takePrefetch(
            final Key key,
            final long now) {
        if (!prefetch_) {
            return false;
        }

        final CacheEntry entry = entries_.get(key);
        if (entry == null || entry.prefetched() || now >= entry.expiresMillis()) {
            return false;
        }

        final long life = entry.expiresMillis() - entry.storedMillis();
        if (entry.expiresMillis() - now > life / PREFETCH_DIVISOR) {
            return false;
        }

        entries_.put(key, new CacheEntry(entry.message(), entry.storedMillis(), entry.expiresMillis(),
                entry.failedMillis(), true));
        return true;
    }

    /**
     * Caches {@code response} under {@code key} if it may be cached, without its OPT record. One
     * that can't be taken out cleanly ({@link Message#withoutOpt}) isn't cached.
     *
     * <p>Returns whether it was.
     */
    public boolean put(
            final Key key,
            final Message upstream,
            final long now) {
        final Message response = upstream.withoutOpt();
        if (capacity_ <= 0 || response == null || response.isTruncated() || response.length() > MAX_CACHED_LENGTH) {
            return false;
        }

        final CachePolicy.Kept kept = policy_.keep(key.type(), response);
        if (kept == null) {
            return false;
        }

        final Message stored = kept.message().withId(0);
        entries_.put(key, new CacheEntry(stored, now, now + kept.lifetimeSeconds() * MILLIS_PER_SECOND));
        stored_++;

        return true;
    }

    /**
     * Every answer not yet expired, or kept to be served stale, least recently used first.
     */
    public List<Saved> save(
            final long now) {
        final ImmutableList.Builder<Saved> saved = ImmutableList.builderWithExpectedSize(entries_.size());
        // Iterating doesn't reorder an access-ordered map; get() would.
        for (final Map.Entry<Key, CacheEntry> e : entries_.entrySet()) {
            final CacheEntry entry = e.getValue();
            if (now < entry.expiresMillis() + staleMillis_) {
                final byte[] message = entry.message().toBytes();
                saved.add(new Saved(e.getKey(), message, now - entry.storedMillis(), entry.expiresMillis() - now));
            }
        }

        return saved.build();
    }

    /**
     * Every answer not yet expired, or kept to be served stale, least recently used first: what the
     * cache page lists. Like {@link #save}, it marks nothing used and counts no hit or miss.
     */
    public List<Listed> list(
            final long now) {
        final ImmutableList.Builder<Listed> listed = ImmutableList.builderWithExpectedSize(entries_.size());
        for (final Map.Entry<Key, CacheEntry> e : entries_.entrySet()) {
            final CacheEntry entry = e.getValue();
            if (now < entry.expiresMillis() + staleMillis_) {
                listed.add(new Listed(e.getKey(), entry.message(), entry.storedMillis(), entry.expiresMillis(),
                        entry.prefetched()));
            }
        }

        return listed.build();
    }

    /**
     * Puts back what {@link #save} gave, Kona having been down {@code downMillis} since: each answer
     * that much older, and gone if it has since expired and is no longer kept to be served stale.
     * Answers saved with an OPT record (before answers were kept without) lose it.
     *
     * <p>Returns how many answers it holds now.
     */
    public int restore(
            final List<Saved> saved,
            final long now,
            final long downMillis) {
        for (final Saved s : saved) {
            final long remaining = s.remainingMillis() - downMillis;
            if (remaining <= -staleMillis_ || capacity_ <= 0) {
                continue;
            }

            try {
                final Message message = Message.parse(s.message());
                final Message bare = message.withoutOpt();
                // Two saved under keys that are now one (with EDNS and without): the later one stays.
                entries_.put(s.key(), new CacheEntry(bare != null ? bare : message, now - s.ageMillis() - downMillis,
                        now + remaining));
            } catch (final DnsWireException e) {
                // Not an answer Kona can read: left out.
            }
        }

        return entries_.size();
    }

    /**
     * Forgets every answer to {@code name}'s {@code type} records, whatever else it was cached under
     * (DO, CD), expired or not.
     *
     * <p>Returns what they were cached under.
     */
    public List<Key> remove(
            final String name,
            final int type) {
        final List<Key> removed = entries_.keySet().stream()
                .filter(key -> key.name().equals(name) && key.type() == type)
                .collect(ImmutableList.toImmutableList());
        removed.forEach(entries_::remove);

        return removed;
    }

    /**
     * Forgets the answer cached for {@code key}, expired or not: upstream has since answered
     * otherwise, with an answer that couldn't be cached in its place.
     */
    public void forget(
            final Key key) {
        entries_.remove(key);
    }

    public void clear() {
        entries_.clear();
    }

    public CacheStats stats(
            final long now) {
        final int expired = (int) entries_.values().stream()
                .filter(e -> now >= e.expiresMillis() && now < e.expiresMillis() + staleMillis_)
                .count();
        return new CacheStats(entries_.size(), expired, capacity_, hits_, misses_, stored_, entries_.evicted());
    }

    @Nullable
    private CacheEntry staleEntry(
            final Key key,
            final long now) {
        final CacheEntry entry = entries_.get(key);
        if (entry == null || now < entry.expiresMillis()) {
            return null;
        }

        if (now >= entry.expiresMillis() + staleMillis_) {
            entries_.remove(key);
            return null;
        }

        return entry;
    }

}
