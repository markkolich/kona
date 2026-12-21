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

package kona.components.views;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import kona.components.dns.DnsConfig;
import kona.components.dns.DnsServer;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.RecordTypes;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Resolver;
import kona.engine.dns.resolve.Rules;
import kona.engine.metrics.Outcome;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The cache page for {@link Views}: every answer the cache holds, classified as the resolver would
 * serve it, filtered, and counted.
 */
/* package */ final class CachePage {

    private static final int CACHE_ANSWERS = 8;
    private static final int MAX_CACHE_ENTRIES = 2_000;

    private final DnsServer dns_;

    private record CacheData(
            List<ResponseCache.Listed> listed,
            long now,
            Instant wallNow) {

        private CacheData {
            checkNotNull(listed, "Listed cannot be null.");
            checkNotNull(wallNow, "Wall now cannot be null.");
        }

    }

    /**
     * A cached answer, and what it is: as {@link CacheEntry#kind()}.
     */
    private record Classified(
            ResponseCache.Listed listed,
            String kind,
            String kindLabel,
            boolean expired) {

        private Classified {
            checkNotNull(listed, "Listed cannot be null.");
            checkNotNull(kind, "Kind cannot be null.");
            checkNotNull(kindLabel, "Kind label cannot be null.");
        }

    }

    /* package */ CachePage(
            final DnsServer dns) {
        dns_ = dns;
    }

    /**
     * What the cache holds: the newest {@code limit} answers that {@code show} lists whose name or
     * records contain {@code filter}, and counts over everything held.
     */
    /* package */ Cache cache(
            final String filter,
            final Views.CacheShow show,
            final int limit) throws Exception {
        final int bounded = Math.clamp(limit, 1, MAX_CACHE_ENTRIES);
        // Only the copy is made on the loop; each answer is immutable, so it's read here.
        final CacheData data = dns_.call(() -> {
            final long now = NettyLoop.now();
            final ResponseCache cache = dns_.getCache();
            return new CacheData(cache.list(now), now, Instant.now());
        });
        final Rules rules = dns_.getConfig().getRules();
        final String text = filter == null ? "" : filter.trim().toLowerCase(Locale.US);
        long blocked = 0L;
        long rebind = 0L;
        long negative = 0L;
        long expired = 0L;
        final List<Classified> matching = Lists.newArrayList();
        for (final ResponseCache.Listed listed : data.listed()) {
            final Classified classified = classify(listed, rules, data.now());
            switch (classified.kind()) {
                case "blocked-upstream" -> blocked++;
                case "rebind" -> rebind++;
                case "negative" -> negative++;
                default -> {
                    // A plain answer: counted only in what's held.
                }
            }

            if (classified.expired()) {
                expired++;
            }

            if (shows(show, classified) && contains(listed, text)) {
                matching.add(classified);
            }
        }

        final Comparator<Classified> newestFirst = Comparator
                .comparingLong((Classified c) -> c.listed().storedMillis())
                .reversed()
                .thenComparing(c -> c.listed().key().name());
        final List<CacheEntry> entries = matching.stream()
                .sorted(newestFirst)
                .limit(bounded)
                .map(c -> cacheEntry(c, data))
                .collect(ImmutableList.toImmutableList());

        final int held = data.listed().size();
        final int capacity = dns_.getConfig().getCacheSize();
        // As the page's "blocked" choice lists them: both are answered with no records.
        final String blockedDetail = rebind > 0
                ? "including " + Formats.count(rebind) + " rebind (a private address)"
                : "answered here with no records";
        final String heldDetail = "of " + Formats.count(capacity) + " (" + Formats.share(held, capacity) + " full)";
        final DnsConfig config = dns_.getConfig();
        final boolean serveExpired = config.isCacheServeExpired();
        final String expiredDetail = "kept " + Formats.duration(config.getCacheStale())
                + (serveExpired ? ", served stale while refreshed" : " for when upstream fails");
        final List<Tile> tiles = ImmutableList.of(
                new Tile("Answers held", Formats.count(held), "", heldDetail),
                new Tile("Blocked upstream", Formats.count(blocked + rebind), "", blockedDetail),
                new Tile("Not found", Formats.count(negative), "", "no such name, or no records of the type"),
                new Tile("Expired", Formats.count(expired), "", expiredDetail));

        return new Cache(tiles, entries, matching.size(), held);
    }

    private static Classified classify(
            final ResponseCache.Listed listed,
            final Rules rules,
            final long now) {
        final Message message = listed.message();
        final boolean expired = now >= listed.expiresMillis();
        final ResponseCache.Key key = listed.key();
        final Optional<Outcome> dropped = Resolver.droppedAs(rules, key.name(), message);
        if (dropped.isPresent()) {
            return new Classified(listed, dropped.get().getId(), dropped.get().getLabel(), expired);
        }

        if (message.rcode() == Rcodes.NXDOMAIN) {
            return new Classified(listed, "negative", "not found", expired);
        }

        if (message.answerCount() == 0) {
            return new Classified(listed, "negative", "no records", expired);
        }

        return new Classified(listed, "answer", "answer", expired);
    }

    private static boolean shows(
            final Views.CacheShow show,
            final Classified classified) {
        return switch (show) {
            case ALL -> true;
            case ANSWERS -> "answer".equals(classified.kind());
            case BLOCKED -> classified.kind().equals(Outcome.BLOCKED_UPSTREAM.getId())
                    || classified.kind().equals(Outcome.REBIND.getId());
            case NEGATIVE -> "negative".equals(classified.kind());
            case EXPIRED -> classified.expired();
        };
    }

    /**
     * Whether the answer's name, or one of its records, contains {@code text} (lower case); any
     * answer does for no text.
     */
    private static boolean contains(
            final ResponseCache.Listed listed,
            final String text) {
        if (text.isEmpty() || listed.key().name().contains(text)) {
            return true;
        }

        return listed.message().summaries(CACHE_ANSWERS).stream()
                .anyMatch(answer -> answer.toLowerCase(Locale.US).contains(text));
    }

    private static CacheEntry cacheEntry(
            final Classified classified,
            final CacheData data) {
        final ResponseCache.Listed listed = classified.listed();
        final ResponseCache.Key key = listed.key();
        final ImmutableList.Builder<String> flags = ImmutableList.builder();
        if (key.dnssecOk()) {
            flags.add("DNSSEC");
        }

        if (key.checkingDisabled()) {
            flags.add("CD");
        }

        final String id = key.name() + "/" + key.type() + "/" + key.dnsClass() + "/" + key.dnssecOk() + "/"
                + key.checkingDisabled();
        final long ageMillis = data.now() - listed.storedMillis();
        final long untilMillis = listed.expiresMillis() - data.now();
        final String expires = untilMillis > 0L
                ? "in " + Formats.duration(Duration.ofMillis(untilMillis))
                : Formats.duration(Duration.ofMillis(-untilMillis)) + " ago";
        final Instant addedAt = data.wallNow().minusMillis(ageMillis);
        final String added = Views.WHEN.format(addedAt);
        final String age = Formats.duration(Duration.ofMillis(ageMillis)) + " ago";
        final Message message = listed.message();

        return new CacheEntry(id, key.name(), RecordTypes.name(key.type()), flags.build(), classified.kind(),
                classified.kindLabel(), Rcodes.name(message.rcode()), message.summaries(CACHE_ANSWERS), added, age,
                expires, classified.expired(), listed.prefetched());
    }

}
