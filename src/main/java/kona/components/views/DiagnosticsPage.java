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
import com.kolich.buildversion.BuildVersion;
import kona.components.dns.DnsServer;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Resolver;
import kona.engine.dns.server.TcpFrontend;
import kona.engine.dns.upstream.Forwarder;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The diagnostics page for {@link Views}: the server, every count since startup, the cache's
 * counts, and each upstream server's.
 */
/* package */ final class DiagnosticsPage {

    private final DnsServer dns_;

    private record DiagnosticsData(
            Resolver.Counters counters,
            ResponseCache.Stats cache,
            List<Forwarder.ServerStats.Snapshot> upstreams,
            int open,
            long refused,
            long logged,
            int logCapacity) {

    }

    /* package */ DiagnosticsPage(
            final DnsServer dns) {
        dns_ = dns;
    }

    /* package */ View.Diagnostics diagnostics() throws Exception {
        final DiagnosticsData data = dns_.call(this::diagnosticsData);
        final BuildVersion build = BuildVersion.getInstance();
        final String up = Formats.duration(Duration.between(dns_.getStartedAt(), Instant.now())) + ", since "
                + Views.WHEN.format(dns_.getStartedAt());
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
                .map(DiagnosticsPage::upstream)
                .collect(ImmutableList.toImmutableList());
        return new View.Diagnostics(server, rows.build(), cacheRows, upstreams);
    }

    /**
     * What the page shows of the DNS server's state, read on its loop.
     */
    private DiagnosticsData diagnosticsData() {
        final Resolver resolver = dns_.getResolver();
        final ResponseCache cache = dns_.getCache();
        final Forwarder forwarder = dns_.getForwarder();
        final TcpFrontend tcpFrontend = dns_.getTcpFrontend();
        final QueryLog log = dns_.getLog();

        return new DiagnosticsData(resolver.counters(), cache.stats(NettyLoop.now()), forwarder.stats(),
                tcpFrontend.getOpen(), tcpFrontend.getRefused(), log.newest(), log.capacity());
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

    private static String capitalize(
            final String label) {
        return label.isEmpty() ? label : Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

}
