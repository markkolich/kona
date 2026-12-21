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
import com.google.common.collect.Maps;
import com.google.common.net.InetAddresses;
import com.kolich.buildversion.BuildVersion;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import kona.components.dns.DnsConfig;
import kona.components.dns.DnsServer;
import kona.components.dns.HostsFileStatus;
import kona.engine.dns.Names;
import kona.engine.dns.RecordTypes;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Resolver;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.metrics.UpstreamMeter;

import javax.annotation.Nullable;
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

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Builds each page's record (in this package) from the {@link DnsServer}: reads what it needs on the
 * DNS loop in one go, then formats it on the caller's thread.
 */
@Component
public final class Views {

    private static final DateTimeFormatter QUERY_TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault());
    /* package */ static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MMM d HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault());

    private static final int RECENT = 12;
    private static final int TOP = 10;
    private static final int MAX_QUERIES = 500;
    private static final int CLIENT_RECENT = 50;

    private final DnsServer dns_;
    private final CachePage cachePage_;
    private final DiagnosticsPage diagnosticsPage_;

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
        cachePage_ = new CachePage(dns);
        diagnosticsPage_ = new DiagnosticsPage(dns);
    }

    public Overview overview() throws Exception {
        final OverviewData data = dns_.call(this::overviewData);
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
        final RateMeter.Snapshot rate = data.rate();
        final String perSecond = String.format(Locale.US, "%.1f a second now", rate.perSecond());
        final String blocked = Formats.count(blockedHere) + " by the hosts file, " + Formats.count(blockedUpstream)
                + " upstream";
        final String median = forwarded.isEmpty() ? "–" : Formats.latency(forwarded.get(forwarded.size() / 2));
        final String medianOf = forwarded.isEmpty() ? "nothing forwarded yet"
                : "median of the last " + Formats.count(forwarded.size()) + " forwarded";
        final List<Tile> tiles = ImmutableList.of(
                new Tile("Queries, last minute", Formats.count(rate.lastMinute()), "", perSecond),
                new Tile("Answered here", Formats.share(here, queries), "", answeredHere),
                new Tile("Blocked", Formats.share(blockedHere + blockedUpstream, queries), "", blocked),
                new Tile("Upstream", median, "", medianOf));

        final List<QueryLog.QueryEvent> events = data.events();
        final List<Query> recent = events.subList(Math.max(0, events.size() - RECENT), events.size())
                .reversed()
                .stream()
                .map(e -> query(e, data.hosts()))
                .collect(ImmutableList.toImmutableList());
        final ImmutableList.Builder<String> warnings = ImmutableList.builder();
        final String error = dns_.getHostsFile().error();
        if (error != null) {
            warnings.add("The hosts file " + dns_.getConfig().getHostsFile() + " " + error
                    + ": every query is forwarded.");
        }

        final List<String> servers = dns_.getUpstreams().stream()
                .map(Formats::upstream)
                .collect(ImmutableList.toImmutableList());
        return new Overview(Formats.duration(Duration.between(dns_.getStartedAt(), Instant.now())),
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

        private QueriesData {
            checkNotNull(events, "Events cannot be null.");
            checkNotNull(hosts, "Hosts cannot be null.");
        }

    }

    /**
     * The queries after {@code after}, oldest first; the newest {@code limit} of them.
     */
    public Queries queries(
            final long after,
            final int limit) throws Exception {
        final int bounded = Math.clamp(limit, 1, MAX_QUERIES);
        final QueriesData data = dns_.call(() -> queriesData(after, bounded));

        return new Queries(data.newest(), data.events().stream()
                .map(e -> query(e, data.hosts()))
                .collect(ImmutableList.toImmutableList()));
    }

    public HostsFile hosts() {
        final HostsFileStatus file = dns_.getHostsFile();
        final EtcHosts.Stats stats = file.hosts().stats();
        final DnsConfig config = dns_.getConfig();
        final Duration interval = config.getHostsReloadInterval();
        final ImmutableList.Builder<Row> rows = ImmutableList.builder();
        rows.add(new Row("Names", Formats.count(stats.names())));
        rows.add(new Row("Blocked names", Formats.count(stats.blockedNames()) + " ("
                + Formats.share(stats.blockedNames(), stats.names()) + ")"));
        rows.add(new Row("Lines", Formats.count(stats.lines())));
        if (stats.skippedLines() + stats.skippedNames() > 0) {
            rows.add(new Row("Skipped", Formats.count(stats.skippedLines()) + " lines and "
                    + Formats.count(stats.skippedNames()) + " names that couldn't be read"));
        }

        if (file.modified() != null) {
            rows.add(new Row("Last changed", WHEN.format(file.modified())));
            rows.add(new Row("Size", Formats.count(file.size()) + " bytes"));
        }

        rows.add(new Row("Read", WHEN.format(file.readAt()) + ", in " + file.millis() + " ms"));
        rows.add(new Row("Answers' TTL", Formats.duration(config.getHostsTtl())));

        return new HostsFile(config.getHostsFile().toString(), rows.build(),
                interval.isZero() || interval.isNegative() ? "never: changes need a restart"
                        : "every " + Formats.duration(interval) + "; changes apply without a restart",
                file.error());
    }

    /**
     * How Kona would answer {@code name}'s {@code type} records now.
     */
    public Lookup lookup(
            final String name,
            final int type) throws Exception {
        final String normalized = Names.normalize(name.trim());
        final Resolver.Preview preview = dns_.call(() -> dns_.getResolver().preview(normalized, type));
        final String tlsName = dns_.getForwarder().getTlsName().orElse(null);
        final String upstreams = String.join(", ", dns_.getUpstreams().stream()
                .map(server -> Formats.server(server, tlsName))
                .collect(ImmutableList.toImmutableList()));
        final Outcome outcome = preview.outcome();
        final String detail = outcome == Outcome.FORWARDED
                ? preview.detail() + " (" + upstreams + ")"
                : preview.detail();

        return new Lookup(normalized, RecordTypes.name(type), outcome.getId(), outcome.getLabel(), detail,
                preview.answers());
    }

    /**
     * What the cache holds: the newest {@code limit} answers that {@code show} lists whose name or
     * records contain {@code filter}, and counts over everything held.
     */
    public Cache cache(
            final String filter,
            final CacheShow show,
            final int limit) throws Exception {
        return cachePage_.cache(filter, show, limit);
    }

    /**
     * Forgets the cached answers to {@code name}'s {@code type} records and asks upstream again now
     * ({@link Resolver#refresh}).
     *
     * <p>Returns how many answers were forgotten; 0 if none was cached.
     */
    public int refresh(
            final String name,
            final int type) throws Exception {
        return dns_.call(() -> dns_.getResolver().refresh(name, type));
    }

    public Diagnostics diagnostics() throws Exception {
        return diagnosticsPage_.diagnostics();
    }

    /**
     * Every client that has asked anything since Kona started, the busiest in the last 24 hours
     * first.
     */
    public Clients clients() throws Exception {
        final ClientsData data = dns_.call(this::clientsData);
        final Instant now = Instant.now();
        final Comparator<ClientHistory.Snapshot> busiestFirst = Comparator
                .comparingLong(ClientHistory.Snapshot::lastDay)
                .reversed()
                .thenComparing(ClientHistory.Snapshot::client);
        final List<ClientRow> rows = data.clients().stream()
                .sorted(busiestFirst)
                .map(c -> clientRow(c, data.hosts(), now))
                .collect(ImmutableList.toImmutableList());
        final String note = "Every client answered since " + WHEN.format(dns_.getStartedAt())
                + ", kept in memory (the " + Formats.count(ClientHistory.MAX_CLIENTS) + " heard from most recently).";

        return new Clients(rows, note);
    }

    /**
     * One client's page, or empty if it hasn't asked anything since Kona started.
     */
    public Optional<ClientDetail> client(
            final String address) throws Exception {
        final ClientData data = dns_.call(() -> clientData(address));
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
        final List<Tile> tiles = ImmutableList.of(
                new Tile("Queries, 24 hours", Formats.count(lastDay), "", sinceStart),
                new Tile("Answered here", Formats.share(hereDay, lastDay), "", hereDetail),
                new Tile("Blocked", Formats.share(blockedDay, lastDay), "", blockedDetail),
                new Tile("Last seen", ago(client.lastSeen(), Instant.now()), "", firstSeen));
        final List<Query> recent = events.subList(Math.max(0, events.size() - CLIENT_RECENT), events.size())
                .reversed()
                .stream()
                .map(e -> query(e, data.hosts()))
                .collect(ImmutableList.toImmutableList());

        return Optional.of(new ClientDetail(address, clientName(address, data.hosts()), tiles,
                clientDay(client, Charts.DAY_CHART), recent,
                "its last " + Formats.count(events.size()) + " queries in the query log",
                top(events, QueryLog.QueryEvent::name, e -> true, null),
                top(events, QueryLog.QueryEvent::name,
                        e -> e.outcome() == Outcome.BLOCKED || e.outcome() == Outcome.BLOCKED_UPSTREAM, null)));
    }

    private record ClientsData(
            List<ClientHistory.Snapshot> clients,
            EtcHosts hosts) {

        private ClientsData {
            checkNotNull(clients, "Clients cannot be null.");
            checkNotNull(hosts, "Hosts cannot be null.");
        }

    }

    private record ClientData(
            Optional<ClientHistory.Snapshot> client,
            List<QueryLog.QueryEvent> events,
            EtcHosts hosts) {

        private ClientData {
            checkNotNull(client, "Client cannot be null.");
            checkNotNull(events, "Events cannot be null.");
            checkNotNull(hosts, "Hosts cannot be null.");
        }

    }

    // Each page's data, read on the DNS server's loop.

    private OverviewData overviewData() {
        final Resolver resolver = dns_.getResolver();
        final RateMeter rate = dns_.getRate();
        final UpstreamMeter upstreamMeter = dns_.getUpstreamMeter();
        final QueryLog log = dns_.getLog();

        return new OverviewData(resolver.counters(), rate.snapshot(NettyLoop.now()), rate.day(NettyLoop.now()),
                upstreamMeter.day(NettyLoop.now()), log.all(), resolver.getHosts());
    }

    private QueriesData queriesData(
            final long after,
            final int limit) {
        final QueryLog log = dns_.getLog();
        final Resolver resolver = dns_.getResolver();

        return new QueriesData(log.newest(), log.after(after, limit), resolver.getHosts());
    }

    private ClientsData clientsData() {
        final ClientHistory clients = dns_.getClients();
        final Resolver resolver = dns_.getResolver();

        return new ClientsData(clients.snapshots(NettyLoop.now()), resolver.getHosts());
    }

    private ClientData clientData(
            final String address) {
        final ClientHistory clients = dns_.getClients();
        final QueryLog log = dns_.getLog();
        final Resolver resolver = dns_.getResolver();

        return new ClientData(clients.snapshot(NettyLoop.now(), address), log.all(), resolver.getHosts());
    }

    private ClientRow clientRow(
            final ClientHistory.Snapshot client,
            final EtcHosts hosts,
            final Instant now) {
        final String blockedShare = Formats.share(sum(client.blockedQuarters()), client.lastDay());
        return new ClientRow(client.client(), clientName(client.client(), hosts), WHEN.format(client.lastSeen()),
                ago(client.lastSeen(), now), Formats.count(client.lastDay()), blockedShare,
                clientDay(client, Charts.CLIENT_ROW_CHART));
    }

    private static Day clientDay(
            final ClientHistory.Snapshot client,
            final Chart chart) {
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

    private Query query(
            final QueryLog.QueryEvent event,
            final EtcHosts hosts) {
        final Outcome outcome = event.outcome();
        return new Query(event.seq(), QUERY_TIME.format(event.time()), event.client(),
                clientName(event.client(), hosts), event.transport(), event.name(), event.type(),
                outcome.getId(), outcome.getLabel(), event.rcode(), event.answers(),
                event.upstream(), Formats.latency(event.micros()), event.detail());
    }

    /**
     * The client's name in the hosts file, without a local domain ("laptop", not
     * "laptop.foobar.local"), or null.
     */
    @Nullable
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

    private List<Top> top(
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
        final Comparator<Map.Entry<String, Long>> byCount = Map.Entry.comparingByValue(Comparator.reverseOrder());
        final Comparator<Map.Entry<String, Long>> mostFirst = byCount.thenComparing(Map.Entry.comparingByKey());

        return counts.entrySet().stream()
                .sorted(mostFirst)
                .limit(TOP)
                .map(e -> new Top(e.getKey(), clientNames == null ? null : clientName(e.getKey(), clientNames),
                        e.getValue(), Formats.share(e.getValue(), total)))
                .collect(ImmutableList.toImmutableList());
    }

}
