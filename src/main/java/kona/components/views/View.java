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

import java.util.List;

/**
 * The pages' records, as {@code /api/v1} serves them and the Vue front end draws them. Values
 * come formatted for display, so the front end does no date or number math; the
 * live chart's per-second counts ({@code /api/v1/rate}) are the one exception.
 */
public final class View {

    private View() {
    }

    /**
     * A headline number on the overview.
     *
     * @param label what it is
     * @param value the number
     * @param unit its unit, or ""
     * @param detail a line under it
     */
    public record Tile(
            String label,
            String value,
            String unit,
            String detail) {

    }

    /**
     * One query, for the query tables.
     *
     * @param seq its sequence number, for the live tail to ask for those after it
     * @param time when, "23:41:05"
     * @param client the client's address
     * @param clientName the client's name in the hosts file, without the local domain, or null
     * @param transport "UDP" or "TCP"
     * @param name the name asked about
     * @param type its record type, "AAAA"
     * @param outcome how it was answered: "hosts", "blocked", "local", "cached", "forwarded",
     *     "blocked-upstream", "rebind", "failed" or "refused"
     * @param outcomeLabel the same in words
     * @param rcode the answer's response code, "NOERROR"
     * @param answers the answer's records, briefly
     * @param upstream the upstream server that answered, or null
     * @param latency how long the answer took, "12 ms"
     * @param detail why, for answers that aren't plain, or null
     */
    public record Query(
            long seq,
            String time,
            String client,
            String clientName,
            String transport,
            String name,
            String type,
            String outcome,
            String outcomeLabel,
            String rcode,
            List<String> answers,
            String upstream,
            String latency,
            String detail) {

    }

    /**
     * Queries after a sequence number, oldest first, for the live tail.
     *
     * @param newest the newest query's sequence number: what to ask for those after next
     * @param queries the queries
     */
    public record Queries(
            long newest,
            List<Query> queries) {

    }

    /**
     * One of the most frequent names or clients.
     *
     * @param name the name, or the client's address
     * @param label the client's name in the hosts file, or null
     * @param count how many queries
     * @param share of all queries in the window
     */
    public record Top(
            String name,
            String label,
            long count,
            String share) {

    }

    /**
     * A chart's size: how many points, and the SVG viewBox they are drawn in.
     *
     * @param points the number of points across 24 hours
     * @param width the viewBox width
     * @param height the viewBox height
     */
    public record Chart(
            int points,
            int width,
            int height) {

    }

    /**
     * Queries over the last 24 hours, by where they were answered, as the live chart counts them:
     * three polylines ("x,y x,y ...") in {@code chart}'s viewBox, on one scale so they compare.
     *
     * @param here the line of queries answered here (hosts file, cache, local names)
     * @param upstream the line of queries answered by upstream
     * @param blocked the line of queries blocked, here or upstream
     * @param latency upstream's median round trip, as an SVG path on a scale of its own, broken where
     *     nothing was forwarded; empty for none (a client's chart has none)
     * @param totalHere how many were answered here, e.g. "12,345"
     * @param totalUpstream how many were answered by upstream
     * @param totalBlocked how many were blocked
     * @param typicalLatency upstream's median round trip over the 24 hours, e.g. "31 ms"; empty for
     *     none
     * @param summary the totals and the busiest minute, in words, for screen readers
     * @param chart the chart's size
     */
    public record Day(
            String here,
            String upstream,
            String blocked,
            String latency,
            String totalHere,
            String totalUpstream,
            String totalBlocked,
            String typicalLatency,
            String summary,
            Chart chart) {

    }

    /**
     * The overview's chart of what was answered without asking upstream: of the queries answered
     * from the hosts file, the cache (fresh or expired) or upstream, the share answered from the
     * cache, and the share from the hosts file.
     *
     * @param day the cache's share over the last 24 hours, e.g. "81%", or "–" for none
     * @param lastHour the cache's share over the last hour
     * @param hostsDay the hosts file's share over the last 24 hours
     * @param hostsLastHour the hosts file's share over the last hour
     * @param line the cache's share each point, as an SVG path in {@code chart}'s viewBox: 0 at the
     *     foot, 100% at the top, broken where there were none
     * @param hostsLine the hosts file's share each point, the same way
     * @param summary the same in words, for screen readers
     * @param chart the chart's size
     */
    public record CacheDay(
            String day,
            String lastHour,
            String hostsDay,
            String hostsLastHour,
            String line,
            String hostsLine,
            String summary,
            Chart chart) {

    }

    /**
     * One upstream server on the overview's chart of response times.
     *
     * @param server its address, e.g. "192.0.2.53"
     * @param name the CSS class its line and key are drawn with, e.g. "server-0"
     * @param typical its median response time over the last 24 hours, e.g. "21 ms", or "–"
     * @param answered how many questions it answered in the last 24 hours
     * @param failed how many it failed or answered with an error: no answer in time, a failed
     *     connection, or SERVFAIL or REFUSED (which a broken domain gets from every server)
     * @param line its median response time each point, as an SVG path on the chart's scale, broken
     *     where it answered nothing
     * @param failures a dot at the chart's foot for each point it failed questions in, as an SVG
     *     path; empty for none
     */
    public record UpstreamDay(
            String server,
            String name,
            String typical,
            String answered,
            String failed,
            String line,
            String failures) {

    }

    /**
     * The overview's chart of each upstream server's response time over the last 24 hours.
     *
     * @param servers each server, in the order they're configured
     * @param scale the response time at the top of the chart, e.g. "40 ms"; empty for none yet. Not shown on
     *        the page at present
     * @param summary every server's in words, for screen readers
     * @param chart the chart's size
     */
    public record UpstreamsDay(
            List<UpstreamDay> servers,
            String scale,
            String summary,
            Chart chart) {

    }

    /**
     * One client on the Clients page.
     *
     * @param address its address
     * @param name its name in the hosts file, or null
     * @param lastSeen when it last asked, e.g. "Nov 29 15:02:05"
     * @param ago how long ago that was, e.g. "12s ago"
     * @param queries its queries in the last 24 hours, e.g. "1,234"
     * @param blockedShare the share of those blocked, e.g. "18%"
     * @param day its last 24 hours, by where its queries were answered
     */
    public record ClientRow(
            String address,
            String name,
            String lastSeen,
            String ago,
            String queries,
            String blockedShare,
            Day day) {

    }

    /**
     * The Clients page: every client that has asked anything since Kona started, busiest first.
     *
     * @param clients the clients
     * @param note what the list covers, e.g. "Since Nov 29 15:02:05, in memory: ..."
     */
    public record Clients(
            List<ClientRow> clients,
            String note) {

    }

    /**
     * One client's page.
     *
     * @param address its address
     * @param name its name in the hosts file, or null
     * @param tiles its headline numbers
     * @param day its last 24 hours, by where its queries were answered
     * @param recent its newest queries in the query log
     * @param window what the query log covers for it, e.g. "its last 230 queries"
     * @param topNames the names it asks about most
     * @param topBlocked the blocked names it asks about most
     */
    public record ClientDetail(
            String address,
            String name,
            List<Tile> tiles,
            Day day,
            List<Query> recent,
            String window,
            List<Top> topNames,
            List<Top> topBlocked) {

    }

    /**
     * The overview.
     *
     * @param tiles the headline numbers
     * @param day the last 24 hours' queries, by where they were answered
     * @param cache the last 24 hours' share of queries answered from the cache
     * @param upstreams the last 24 hours' response times of each upstream server
     * @param recent the newest queries
     * @param window what the top lists cover, "the last 10,000 queries"
     * @param topNames the names asked about most
     * @param topBlocked the blocked names asked about most
     * @param topClients the clients that ask most
     * @param warnings anything wrong, e.g. a hosts file that couldn't be read
     * @param uptime how long Kona has been up, e.g. "3 days, 4 hours"
     * @param build the build running
     */
    public record Overview(
            String uptime,
            String build,
            List<Tile> tiles,
            Day day,
            CacheDay cache,
            UpstreamsDay upstreams,
            List<Query> recent,
            String window,
            List<Top> topNames,
            List<Top> topBlocked,
            List<Top> topClients,
            List<String> warnings) {

    }

    /**
     * A label and its value.
     */
    public record Row(
            String label,
            String value) {

    }

    /**
     * The hosts page.
     *
     * @param file the hosts file's path
     * @param rows what was read, and when
     * @param reload how often it's checked for changes
     * @param error why it couldn't be read, or null
     */
    public record HostsFile(
            String file,
            List<Row> rows,
            String reload,
            String error) {

    }

    /**
     * How Kona would answer a question now, for the lookup on the hosts page.
     *
     * @param name the name, lower case
     * @param type its record type
     * @param outcome as {@link Query#outcome()}
     * @param outcomeLabel the same in words
     * @param detail why, or null
     * @param answers what it would answer, briefly
     */
    public record Lookup(
            String name,
            String type,
            String outcome,
            String outcomeLabel,
            String detail,
            List<String> answers) {

    }

    /**
     * One answer in the cache, for the cache page.
     *
     * @param id what it's cached under, unique on the page: the name, type and flags
     * @param name the name it answers
     * @param type its record type, "AAAA"
     * @param flags what the client's query had that the copy is cached under: "DNSSEC", "CD"
     * @param kind what it is: "answer", "blocked-upstream", "rebind" or "negative"
     * @param kindLabel the same in words: "not found" or "no records" for a negative answer
     * @param rcode its response code, "NOERROR"
     * @param answers its records, briefly
     * @param added when it was cached, "Dec 8 11:02:05"
     * @param age how long ago that was, "12m 03s ago"
     * @param expires when it expires, "in 47m 12s", or expired, "3m 05s ago"
     * @param expired whether it has expired, and is kept only to be served if upstream fails
     * @param refreshing whether a refresh ahead of its expiry has been sent
     */
    public record CacheEntry(
            String id,
            String name,
            String type,
            List<String> flags,
            String kind,
            String kindLabel,
            String rcode,
            List<String> answers,
            String added,
            String age,
            String expires,
            boolean expired,
            boolean refreshing) {

    }

    /**
     * The cache page: what the cache holds, newest first.
     *
     * @param tiles the headline numbers, over everything held
     * @param entries the newest answers that match what was asked for, at most the limit asked for
     * @param matched how many answers match, of which {@code entries} are the newest
     * @param held how many answers it holds
     */
    public record Cache(
            List<Tile> tiles,
            List<CacheEntry> entries,
            int matched,
            int held) {

    }

    /**
     * One upstream server's counts.
     *
     * @param server what it's called, e.g. "192.0.2.53 over TLS (abc123.dns.nextdns.io)"
     * @param sent questions sent to it
     * @param won its answers that were used, and their share
     * @param errors its error answers, and questions it couldn't answer over a failed connection
     * @param timeouts questions it didn't answer in time
     * @param rejected answers that weren't to the question asked
     * @param tcp questions asked again over TCP for a truncated answer
     * @param connections over TLS, the connections set up with it and how many failed, e.g.
     *     "3 (0 failed)"; null for plain DNS
     * @param rtt its smoothed round trip, e.g. "31 ms"
     */
    public record Upstream(
            String server,
            String sent,
            String won,
            String errors,
            String timeouts,
            String rejected,
            String tcp,
            String connections,
            String rtt) {

    }

    /**
     * The diagnostics page.
     *
     * @param server the server itself
     * @param counters queries since startup, by how they were answered
     * @param cache the cache
     * @param upstreams each upstream server
     */
    public record Diagnostics(
            List<Row> server,
            List<Row> counters,
            List<Row> cache,
            List<Upstream> upstreams) {

    }

}
