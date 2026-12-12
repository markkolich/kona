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

package kona.components.views;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.net.InetAddresses;
import com.kolich.buildversion.BuildVersion;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import kona.components.dns.DnsServer;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.Message;
import kona.engine.dns.Names;
import kona.engine.dns.Rcodes;
import kona.engine.dns.RecordTypes;
import kona.engine.dns.resolve.Rules;
import kona.engine.hosts.EtcHosts;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.metrics.UpstreamMeter;
import kona.engine.dns.resolve.Resolver;
import kona.engine.dns.upstream.Forwarder;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Builds each page's {@link View} record from the {@link DnsServer}: reads what it needs on the
 * DNS loop in one go, then formats it on the caller's thread.
 */
@Component
public final class Views {

    private static final DateTimeFormatter QUERY_TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MMM d HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault());

    private static final int RECENT = 12;
    private static final int TOP = 10;
    private static final int MAX_QUERIES = 500;
    private static final int CLIENT_RECENT = 50;
    private static final int CACHE_ANSWERS = 8;
    private static final int MAX_CACHE_ENTRIES = 2_000;

    private final DnsServer dns_;

    /**
     * Which of the cached answers the cache page lists.
     */
    public enum CacheShow {
        /**
         * Every one.
         */
        ALL,
        /**
         * Answers passed on as they came.
         */
        ANSWERS,
        /**
         * Answers dropped when served: blocked upstream, or rebinding.
         */
        BLOCKED,
        /**
         * Not found, or no records of the type.
         */
        NEGATIVE,
        /**
         * Expired, kept to be served stale.
         */
        EXPIRED;

        /**
         * The one called {@code name}, in any case, or empty.
         */
        public static Optional<CacheShow> of(
                final String name) {
            return Arrays.stream(values()).filter(s -> s.name().equalsIgnoreCase(name)).findFirst();
        }
    }

    @Injectable
    public Views(
            final DnsServer dns) {
        dns_ = dns;
    }

    private record OverviewData(
            Resolver.Counters counters,
            RateMeter.Snapshot rate,
            RateMeter.Day day,
            List<UpstreamMeter.Day> upstreams,
            List<QueryLog.QueryEvent> events,
            EtcHosts hosts) {

    }

    public View.Overview overview() throws Exception {
        final OverviewData data = dns_.call(() -> new OverviewData(dns_.getResolver().counters(),
                dns_.getRate().snapshot(NettyLoop.now()), dns_.getRate().day(NettyLoop.now()),
                dns_.getUpstreamMeter().day(NettyLoop.now()), dns_.getLog().all(), dns_.getResolver().getHosts()));
        final Resolver.Counters counters = data.counters();
        final long queries = counters.queries();
        // Blocks upstream made once and then served from the cache count as answered here too.
        final long here = counters.count(Outcome.HOSTS) + counters.count(Outcome.CACHED)
                + counters.count(Outcome.STALE) + counters.count(Outcome.LOCAL) + counters.blockedFromCache();
        final long blockedHere = counters.count(Outcome.BLOCKED);
        final long blockedUpstream = counters.count(Outcome.BLOCKED_UPSTREAM);
        final List<Long> forwarded = data.events().stream()
                .filter(e -> e.outcome() == Outcome.FORWARDED)
                .map(QueryLog.QueryEvent::micros)
                .sorted()
                .collect(ImmutableList.toImmutableList());
        final String answeredHere = "hosts file, cache and local names, since " + WHEN.format(dns_.getStartedAt());
        final String perSecond = String.format(Locale.US, "%.1f a second now", data.rate().perSecond());
        final String blocked = Formats.count(blockedHere) + " by the hosts file, " + Formats.count(blockedUpstream)
                + " upstream";
        final String median = forwarded.isEmpty() ? "–" : Formats.latency(forwarded.get(forwarded.size() / 2));
        final String medianOf = forwarded.isEmpty() ? "nothing forwarded yet"
                : "median of the last " + Formats.count(forwarded.size()) + " forwarded";
        final List<View.Tile> tiles = ImmutableList.of(
                new View.Tile("Queries, last minute", Formats.count(data.rate().lastMinute()), "", perSecond),
                new View.Tile("Answered here", Formats.share(here, queries), "", answeredHere),
                new View.Tile("Blocked", Formats.share(blockedHere + blockedUpstream, queries), "", blocked),
                new View.Tile("Upstream", median, "", medianOf));

        final List<QueryLog.QueryEvent> events = data.events();
        final List<View.Query> recent = events.subList(Math.max(0, events.size() - RECENT), events.size())
                .reversed().stream()
                .map(e -> query(e, data.hosts()))
                .collect(ImmutableList.toImmutableList());
        final ImmutableList.Builder<String> warnings = ImmutableList.builder();
        final String error = dns_.getHostsFile().error();
        if (error != null) {
            warnings.add("The hosts file " + dns_.getConfig().getHostsFile() + " " + error
                    + ": every query is forwarded.");
        }
        final List<String> servers = dns_.getUpstreams().stream().map(Formats::upstream).toList();
        return new View.Overview(Formats.duration(Duration.between(dns_.getStartedAt(), Instant.now())),
                BuildVersion.getInstance().getBuildNumber(), tiles, Charts.day(data.day(), Charts.DAY_CHART),
                Charts.cacheDay(data.day(), Charts.DAY_CHART),
                Charts.upstreamsDay(data.upstreams(), servers, Charts.DAY_CHART), recent,
                "the last " + Formats.count(events.size()) + " queries",
                top(events, QueryLog.QueryEvent::name, e -> true, null),
                top(events, QueryLog.QueryEvent::name,
                        e -> e.outcome() == Outcome.BLOCKED || e.outcome() == Outcome.BLOCKED_UPSTREAM, null),
                top(events, QueryLog.QueryEvent::client, e -> true, data.hosts()),
                warnings.build());
    }

    public RateMeter.Live rate() throws Exception {
        return dns_.call(() -> dns_.getRate().live(NettyLoop.now()));
    }

    private record QueriesData(
            long newest,
            List<QueryLog.QueryEvent> events,
            EtcHosts hosts) {

    }

    /**
     * The queries after {@code after}, oldest first; the newest {@code limit} of them.
     */
    public View.Queries queries(
            final long after,
            final int limit) throws Exception {
        final int bounded = Math.max(1, Math.min(MAX_QUERIES, limit));
        final QueriesData data = dns_.call(() -> new QueriesData(dns_.getLog().newest(),
                dns_.getLog().after(after, bounded), dns_.getResolver().getHosts()));
        return new View.Queries(data.newest(), data.events().stream()
                .map(e -> query(e, data.hosts()))
                .collect(ImmutableList.toImmutableList()));
    }

    public View.HostsFile hosts() {
        final DnsServer.HostsFile file = dns_.getHostsFile();
        final EtcHosts.Stats stats = file.hosts().stats();
        final Duration interval = dns_.getConfig().getHostsReloadInterval();
        final ImmutableList.Builder<View.Row> rows = ImmutableList.builder();
        rows.add(new View.Row("Names", Formats.count(stats.names())));
        rows.add(new View.Row("Blocked names", Formats.count(stats.blockedNames()) + " ("
                + Formats.share(stats.blockedNames(), stats.names()) + ")"));
        rows.add(new View.Row("Lines", Formats.count(stats.lines())));
        if (stats.skippedLines() + stats.skippedNames() > 0) {
            rows.add(new View.Row("Skipped", Formats.count(stats.skippedLines()) + " lines and "
                    + Formats.count(stats.skippedNames()) + " names that couldn't be read"));
        }
        if (file.modified() != null) {
            rows.add(new View.Row("Last changed", WHEN.format(file.modified())));
            rows.add(new View.Row("Size", Formats.count(file.size()) + " bytes"));
        }
        rows.add(new View.Row("Read", WHEN.format(file.readAt()) + ", in " + file.millis() + " ms"));
        rows.add(new View.Row("Answers' TTL", Formats.duration(dns_.getConfig().getHostsTtl())));
        return new View.HostsFile(dns_.getConfig().getHostsFile().toString(), rows.build(),
                interval.isZero() || interval.isNegative() ? "never: changes need a restart"
                        : "every " + Formats.duration(interval) + "; changes apply without a restart",
                file.error());
    }

    /**
     * How Kona would answer {@code name}'s {@code type} records now.
     */
    public View.Lookup lookup(
            final String name,
            final int type) throws Exception {
        final String normalized = Names.normalize(name.trim());
        final Resolver.Preview preview = dns_.call(() -> dns_.getResolver().preview(normalized, type));
        final String tlsName = dns_.getForwarder().getTlsName().orElse(null);
        final String upstreams = String.join(", ", dns_.getUpstreams().stream()
                .map(server -> Formats.server(server, tlsName)).toList());
        final String detail = preview.outcome() == Outcome.FORWARDED
                ? preview.detail() + " (" + upstreams + ")"
                : preview.detail();
        return new View.Lookup(normalized, RecordTypes.name(type), preview.outcome().getId(),
                preview.outcome().getLabel(), detail, preview.answers());
    }

    private record CacheData(
            List<ResponseCache.Listed> listed,
            long now,
            Instant wallNow) {

    }

    /**
     * A cached answer, and what it is: as {@link View.CacheEntry#kind()}.
     */
    private record Classified(
            ResponseCache.Listed listed,
            String kind,
            String kindLabel,
            boolean expired) {

    }

    /**
     * What the cache holds: the newest {@code limit} answers that {@code show} lists whose name or
     * records contain {@code filter}, and counts over everything held.
     */
    public View.Cache cache(
            final String filter,
            final CacheShow show,
            final int limit) throws Exception {
        final int bounded = Math.max(1, Math.min(MAX_CACHE_ENTRIES, limit));
        // Only the copy is made on the loop; each answer is immutable, so it's read here.
        final CacheData data = dns_.call(() -> {
            final long now = NettyLoop.now();
            return new CacheData(dns_.getCache().list(now), now, Instant.now());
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
                .comparingLong((Classified c) -> c.listed().storedMillis()).reversed()
                .thenComparing(c -> c.listed().key().name());
        final List<View.CacheEntry> entries = matching.stream()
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
        final boolean serveExpired = dns_.getConfig().isCacheServeExpired();
        final String expiredDetail = "kept " + Formats.duration(dns_.getConfig().getCacheStale())
                + (serveExpired ? ", served stale while refreshed" : " for when upstream fails");
        final List<View.Tile> tiles = ImmutableList.of(
                new View.Tile("Answers held", Formats.count(held), "", heldDetail),
                new View.Tile("Blocked upstream", Formats.count(blocked + rebind), "", blockedDetail),
                new View.Tile("Not found", Formats.count(negative), "", "no such name, or no records of the type"),
                new View.Tile("Expired", Formats.count(expired), "", expiredDetail));
        return new View.Cache(tiles, entries, matching.size(), held);
    }

    /**
     * Forgets the cached answers to {@code name}'s {@code type} records and asks upstream again now
     * ({@link Resolver#refresh}).
     *
     * @return how many answers were forgotten; 0 if none was cached
     */
    public int refresh(
            final String name,
            final int type) throws Exception {
        return dns_.call(() -> dns_.getResolver().refresh(name, type));
    }

    private static Classified classify(
            final ResponseCache.Listed listed,
            final Rules rules,
            final long now) {
        final Message message = listed.message();
        final boolean expired = now >= listed.expiresMillis();
        final Optional<Outcome> dropped = Resolver.droppedAs(rules, listed.key().name(), message);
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
            final CacheShow show,
            final Classified classified) {
        return switch (show) {
            case ALL -> true;
            case ANSWERS -> classified.kind().equals("answer");
            case BLOCKED -> classified.kind().equals(Outcome.BLOCKED_UPSTREAM.getId())
                    || classified.kind().equals(Outcome.REBIND.getId());
            case NEGATIVE -> classified.kind().equals("negative");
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

    private static View.CacheEntry cacheEntry(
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
        final String added = WHEN.format(data.wallNow().minusMillis(ageMillis));
        final String age = Formats.duration(Duration.ofMillis(ageMillis)) + " ago";
        final Message message = listed.message();
        return new View.CacheEntry(id, key.name(), RecordTypes.name(key.type()), flags.build(), classified.kind(),
                classified.kindLabel(), Rcodes.name(message.rcode()), message.summaries(CACHE_ANSWERS), added, age,
                expires, classified.expired(), listed.prefetched());
    }

    private record DiagnosticsData(
            Resolver.Counters counters,
            ResponseCache.Stats cache,
            List<Forwarder.ServerStats.Snapshot> upstreams,
            int open,
            long refused,
            long logged,
            int logCapacity) {

    }

    public View.Diagnostics diagnostics() throws Exception {
        final DiagnosticsData data = dns_.call(() -> new DiagnosticsData(dns_.getResolver().counters(),
                dns_.getCache().stats(NettyLoop.now()), dns_.getForwarder().stats(), dns_.getTcpFrontend().getOpen(),
                dns_.getTcpFrontend().getRefused(), dns_.getLog().newest(), dns_.getLog().capacity()));
        final BuildVersion build = BuildVersion.getInstance();
        final String up = Formats.duration(Duration.between(dns_.getStartedAt(), Instant.now())) + ", since "
                + WHEN.format(dns_.getStartedAt());
        final String listening = Formats.address(dns_.getUdpAddress()) + " (UDP), "
                + Formats.address(dns_.getTcpAddress()) + " (TCP)";
        final String connections = data.open() + " open, " + Formats.count(data.refused()) + " refused";
        final String logged = Formats.count(Math.min(data.logged(), data.logCapacity())) + " of "
                + Formats.count(data.logCapacity()) + " kept";
        final String java = System.getProperty("java.runtime.version", System.getProperty("java.version"));
        final List<View.Row> server = ImmutableList.of(
                new View.Row("Version", build.getVersion() + " (" + build.getBuildNumber() + ")"),
                new View.Row("Up", up),
                new View.Row("Listening", listening),
                new View.Row("Socket transport", dns_.getTransport()),
                new View.Row("TCP connections", connections),
                new View.Row("Query log", logged),
                new View.Row("Java", java));

        final Resolver.Counters counters = data.counters();
        final long queries = counters.queries();
        final ImmutableList.Builder<View.Row> rows = ImmutableList.builder();
        rows.add(new View.Row("Queries", Formats.count(queries) + " (" + Formats.count(counters.udp()) + " UDP, "
                + Formats.count(counters.tcp()) + " TCP)"));
        for (final Outcome outcome : Outcome.values()) {
            final long count = counters.count(outcome);
            rows.add(new View.Row(capitalize(outcome.getLabel()), Formats.count(count) + " ("
                    + Formats.share(count, queries) + ")"));
        }
        rows.add(new View.Row("Not a query (dropped)", Formats.count(counters.malformed())));
        rows.add(new View.Row("Failed on a bug (logged)", Formats.count(counters.failed())));
        rows.add(new View.Row("Waiting on upstream", String.valueOf(counters.pending())));
        rows.add(new View.Row("Refreshed before expiry (prefetch)", Formats.count(counters.prefetched())));
        rows.add(new View.Row("Served stale, then refreshed", Formats.count(counters.expiredRefreshed())));

        final ResponseCache.Stats cache = data.cache();
        final String hits = Formats.count(cache.hits()) + " (" + Formats.share(cache.hits(),
                cache.hits() + cache.misses()) + ")";
        final List<View.Row> cacheRows = ImmutableList.of(
                new View.Row("Answers held", Formats.count(cache.size()) + " of " + Formats.count(cache.capacity())),
                new View.Row("Of those, expired, kept to serve stale", Formats.count(cache.expired())),
                new View.Row("Hits", hits),
                new View.Row("Misses", Formats.count(cache.misses())),
                new View.Row("Stored", Formats.count(cache.stored())),
                new View.Row("Evicted early", Formats.count(cache.evicted())));

        final List<View.Upstream> upstreams = data.upstreams().stream()
                .map(Views::upstream)
                .collect(ImmutableList.toImmutableList());
        return new View.Diagnostics(server, rows.build(), cacheRows, upstreams);
    }

    private static View.Upstream upstream(
            final Forwarder.ServerStats.Snapshot u) {
        final String won = Formats.count(u.won()) + " (" + Formats.share(u.won(), u.sent()) + ")";
        final String rtt = u.smoothedMicros() < 0 ? "–" : Formats.latency(u.smoothedMicros());
        final String connections = u.tlsName() == null ? null
                : Formats.count(u.connections()) + " (" + Formats.count(u.connectFailures()) + " failed)";
        return new View.Upstream(Formats.server(u.server(), u.tlsName()), Formats.count(u.sent()), won,
                Formats.count(u.errors()), Formats.count(u.timeouts()), Formats.count(u.rejected()),
                Formats.count(u.tcp()), connections, rtt);
    }

    private record ClientsData(
            List<ClientHistory.Snapshot> clients,
            EtcHosts hosts) {

    }

    private record ClientData(
            Optional<ClientHistory.Snapshot> client,
            List<QueryLog.QueryEvent> events,
            EtcHosts hosts) {

    }

    /**
     * Every client that has asked anything since Kona started, the busiest in the last 24 hours
     * first.
     */
    public View.Clients clients() throws Exception {
        final ClientsData data = dns_.call(() -> new ClientsData(dns_.getClients().snapshots(NettyLoop.now()),
                dns_.getResolver().getHosts()));
        final Instant now = Instant.now();
        final Comparator<ClientHistory.Snapshot> busiestFirst = Comparator
                .comparingLong(ClientHistory.Snapshot::lastDay).reversed()
                .thenComparing(ClientHistory.Snapshot::client);
        final List<View.ClientRow> rows = data.clients().stream()
                .sorted(busiestFirst)
                .map(c -> clientRow(c, data.hosts(), now))
                .collect(ImmutableList.toImmutableList());
        final String note = "Every client answered since " + WHEN.format(dns_.getStartedAt())
                + ", kept in memory (the " + Formats.count(ClientHistory.MAX_CLIENTS) + " heard from most recently).";
        return new View.Clients(rows, note);
    }

    /**
     * One client's page, or empty if it hasn't asked anything since Kona started.
     */
    public Optional<View.ClientDetail> client(
            final String address) throws Exception {
        final ClientData data = dns_.call(() -> new ClientData(dns_.getClients().snapshot(NettyLoop.now(), address),
                dns_.getLog().all(), dns_.getResolver().getHosts()));
        if (data.client().isEmpty()) {
            return Optional.empty();
        }
        final ClientHistory.Snapshot client = data.client().get();
        final List<QueryLog.QueryEvent> events = data.events().stream()
                .filter(e -> e.client().equals(address))
                .collect(ImmutableList.toImmutableList());
        final long lastDay = client.lastDay();
        final long blockedDay = sum(client.blockedQuarters());
        final long hereDay = sum(client.hereQuarters());
        final String sinceStart = Formats.count(client.queries()) + " since Kona started";
        final String hereDetail = "hosts file, cache and local names";
        final String blockedDetail = Formats.count(blockedDay) + " in 24 hours";
        final String firstSeen = "first seen " + WHEN.format(client.firstSeen());
        final List<View.Tile> tiles = ImmutableList.of(
                new View.Tile("Queries, 24 hours", Formats.count(lastDay), "", sinceStart),
                new View.Tile("Answered here", Formats.share(hereDay, lastDay), "", hereDetail),
                new View.Tile("Blocked", Formats.share(blockedDay, lastDay), "", blockedDetail),
                new View.Tile("Last seen", ago(client.lastSeen(), Instant.now()), "", firstSeen));
        final List<View.Query> recent = events.subList(Math.max(0, events.size() - CLIENT_RECENT), events.size())
                .reversed().stream()
                .map(e -> query(e, data.hosts()))
                .collect(ImmutableList.toImmutableList());
        return Optional.of(new View.ClientDetail(address, clientName(address, data.hosts()), tiles,
                clientDay(client, Charts.DAY_CHART), recent,
                "its last " + Formats.count(events.size()) + " queries in the query log",
                top(events, QueryLog.QueryEvent::name, e -> true, null),
                top(events, QueryLog.QueryEvent::name,
                        e -> e.outcome() == Outcome.BLOCKED || e.outcome() == Outcome.BLOCKED_UPSTREAM, null)));
    }

    private View.ClientRow clientRow(
            final ClientHistory.Snapshot client,
            final EtcHosts hosts,
            final Instant now) {
        final String blockedShare = Formats.share(sum(client.blockedQuarters()), client.lastDay());
        return new View.ClientRow(client.client(), clientName(client.client(), hosts), WHEN.format(client.lastSeen()),
                ago(client.lastSeen(), now), Formats.count(client.lastDay()), blockedShare,
                clientDay(client, Charts.CLIENT_ROW_CHART));
    }

    private static View.Day clientDay(
            final ClientHistory.Snapshot client,
            final View.Chart chart) {
        return Charts.day(client.hereQuarters(), client.upstreamQuarters(), client.blockedQuarters(), null, chart);
    }

    private static String ago(
            final Instant then,
            final Instant now) {
        return Formats.duration(Duration.between(then, now)) + " ago";
    }

    private static long sum(
            final List<Long> values) {
        return values.stream().mapToLong(Long::longValue).sum();
    }

    private View.Query query(
            final QueryLog.QueryEvent event,
            final EtcHosts hosts) {
        return new View.Query(event.seq(), QUERY_TIME.format(event.time()), event.client(),
                clientName(event.client(), hosts), event.transport(), event.name(), event.type(),
                event.outcome().getId(), event.outcome().getLabel(), event.rcode(), event.answers(),
                event.upstream(), Formats.latency(event.micros()), event.detail());
    }

    /**
     * The client's name in the hosts file, without a local domain ("laptop", not
     * "laptop.foobar.local"), or null.
     */
    private String clientName(
            final String client,
            final EtcHosts hosts) {
        // Never a lookup: the log holds literals, and anything else isn't a client's address.
        if (!InetAddresses.isInetAddress(client)) {
            return null;
        }
        return hosts.nameOf(InetAddresses.forString(client))
                .map(name -> {
                    final String domain = dns_.getConfig().getRules().localDomainOf(name);
                    return domain != null && name.length() > domain.length()
                            ? name.substring(0, name.length() - domain.length() - 1) : name;
                })
                .orElse(null);
    }

    private List<View.Top> top(
            final List<QueryLog.QueryEvent> events,
            final Function<QueryLog.QueryEvent, String> key,
            final Predicate<QueryLog.QueryEvent> filter,
            final EtcHosts clientNames) {
        final Map<String, Long> counts = Maps.newHashMap();
        for (final QueryLog.QueryEvent event : events) {
            if (filter.test(event)) {
                counts.merge(key.apply(event), 1L, Long::sum);
            }
        }
        final long total = events.size();
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(TOP)
                .map(e -> new View.Top(e.getKey(), clientNames == null ? null : clientName(e.getKey(), clientNames),
                        e.getValue(), Formats.share(e.getValue(), total)))
                .collect(ImmutableList.toImmutableList());
    }

    private static String capitalize(
            final String label) {
        return label.isEmpty() ? label : Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

}
