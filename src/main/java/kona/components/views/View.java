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
     * <p>{@code label}: what it is. {@code value}: the number. {@code unit}: its unit, or "".
     * {@code detail}: a line under it.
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
     * <p>{@code seq}: its sequence number, for the live tail to ask for those after it.
     * {@code time}: when, "23:41:05". {@code client}: the client's address. {@code clientName}: the
     * client's name in the hosts file, without the local domain, or null. {@code transport}: "UDP"
     * or "TCP". {@code name}: the name asked about. {@code type}: its record type, "AAAA".
     * {@code outcome}: how it was answered: "hosts", "blocked", "local", "cached", "forwarded",
     * "blocked-upstream", "rebind", "failed" or "refused". {@code outcomeLabel}: the same in words.
     * {@code rcode}: the answer's response code, "NOERROR". {@code answers}: the answer's records,
     * briefly. {@code upstream}: the upstream server that answered, or null. {@code latency}: how
     * long the answer took, "12 ms". {@code detail}: why, for answers that aren't plain, or null.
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
     * <p>{@code newest}: the newest query's sequence number: what to ask for those after next.
     */
    public record Queries(
            long newest,
            List<Query> queries) {

    }

    /**
     * One of the most frequent names or clients.
     *
     * <p>{@code name}: the name, or the client's address. {@code label}: the client's name in the
     * hosts file, or null. {@code count}: how many queries. {@code share}: of all queries in the
     * window.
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
     * <p>{@code points}: the number of points across 24 hours. {@code width}: the viewBox width.
     * {@code height}: the viewBox height.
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
     * <p>{@code here}: the line of queries answered here (hosts file, cache, local names).
     * {@code upstream}: the line of queries answered by upstream. {@code blocked}: the line of
     * queries blocked, here or upstream. {@code latency}: upstream's median round trip, as an SVG
     * path on a scale of its own, broken where nothing was forwarded; empty for none (a client's
     * chart has none). {@code totalHere}: how many were answered here, e.g. "12,345".
     * {@code totalUpstream}: how many were answered by upstream. {@code totalBlocked}: how many
     * were blocked. {@code typicalLatency}: upstream's median round trip over the 24 hours, e.g.
     * "31 ms"; empty for none. {@code summary}: the totals and the busiest minute, in words, for
     * screen readers. {@code chart}: the chart's size.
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
     * <p>{@code day}: the cache's share over the last 24 hours, e.g. "81%", or "–" for none.
     * {@code lastHour}: the cache's share over the last hour. {@code hostsDay}: the hosts file's
     * share over the last 24 hours. {@code hostsLastHour}: the hosts file's share over the last
     * hour. {@code line}: the cache's share each point, as an SVG path in {@code chart}'s viewBox:
     * 0 at the foot, 100% at the top, broken where there were none. {@code hostsLine}: the hosts
     * file's share each point, the same way. {@code summary}: the same in words, for screen
     * readers. {@code chart}: the chart's size.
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
     * <p>{@code server}: its address, e.g. "192.0.2.53". {@code name}: the CSS class its line and
     * key are drawn with, e.g. "server-0". {@code typical}: its median response time over the last
     * 24 hours, e.g. "21 ms", or "–". {@code answered}: how many questions it answered in the last
     * 24 hours. {@code failed}: how many it failed or answered with an error: no answer in time, a
     * failed connection, or SERVFAIL or REFUSED (which a broken domain gets from every server).
     * {@code line}: its median response time each point, as an SVG path on the chart's scale,
     * broken where it answered nothing. {@code failures}: a dot at the chart's foot for each point
     * it failed questions in, as an SVG path; empty for none.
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
     * <p>{@code servers}: each server, in the order they're configured. {@code scale}: the response
     * time at the top of the chart, e.g. "40 ms"; empty for none yet. Not shown on the page at
     * present. {@code summary}: every server's in words, for screen readers. {@code chart}: the
     * chart's size.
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
     * <p>{@code address}: its address. {@code name}: its name in the hosts file, or null.
     * {@code lastSeen}: when it last asked, e.g. "Nov 29 15:02:05". {@code ago}: how long ago that
     * was, e.g. "12s ago". {@code queries}: its queries in the last 24 hours, e.g. "1,234".
     * {@code blockedShare}: the share of those blocked, e.g. "18%". {@code day}: its last 24 hours,
     * by where its queries were answered.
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
     * <p>{@code note}: what the list covers, e.g. "Since Nov 29 15:02:05, in memory: ...".
     */
    public record Clients(
            List<ClientRow> clients,
            String note) {

    }

    /**
     * One client's page.
     *
     * <p>{@code address}: its address. {@code name}: its name in the hosts file, or null.
     * {@code tiles}: its headline numbers. {@code day}: its last 24 hours, by where its queries
     * were answered. {@code recent}: its newest queries in the query log. {@code window}: what the
     * query log covers for it, e.g. "its last 230 queries". {@code topNames}: the names it asks
     * about most. {@code topBlocked}: the blocked names it asks about most.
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
     * <p>{@code tiles}: the headline numbers. {@code day}: the last 24 hours' queries, by where
     * they were answered. {@code cache}: the last 24 hours' share of queries answered from the
     * cache. {@code upstreams}: the last 24 hours' response times of each upstream server.
     * {@code recent}: the newest queries. {@code window}: what the top lists cover, "the last
     * 10,000 queries". {@code topNames}: the names asked about most. {@code topBlocked}: the
     * blocked names asked about most. {@code topClients}: the clients that ask most.
     * {@code warnings}: anything wrong, e.g. a hosts file that couldn't be read. {@code uptime}:
     * how long Kona has been up, e.g. "3 days, 4 hours". {@code build}: the build running.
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
     * <p>{@code file}: the hosts file's path. {@code rows}: what was read, and when.
     * {@code reload}: how often it's checked for changes. {@code error}: why it couldn't be read,
     * or null.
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
     * <p>{@code name}: the name, lower case. {@code type}: its record type. {@code outcome}: as
     * {@link Query#outcome()}. {@code outcomeLabel}: the same in words. {@code detail}: why, or
     * null. {@code answers}: what it would answer, briefly.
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
     * <p>{@code id}: what it's cached under, unique on the page: the name, type and flags.
     * {@code name}: the name it answers. {@code type}: its record type, "AAAA". {@code flags}: what
     * the client's query had that the copy is cached under: "DNSSEC", "CD". {@code kind}: what it
     * is: "answer", "blocked-upstream", "rebind" or "negative". {@code kindLabel}: the same in
     * words: "not found" or "no records" for a negative answer. {@code rcode}: its response code,
     * "NOERROR". {@code answers}: its records, briefly. {@code added}: when it was cached, "Dec 8
     * 11:02:05". {@code age}: how long ago that was, "12m 03s ago". {@code expires}: when it
     * expires, "in 47m 12s", or expired, "3m 05s ago". {@code expired}: whether it has expired, and
     * is kept to be served stale. {@code refreshing}: whether a refresh ahead of its expiry has
     * been sent.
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
     * <p>{@code tiles}: the headline numbers, over everything held. {@code entries}: the newest
     * answers that match what was asked for, at most the limit asked for. {@code matched}: how many
     * answers match, of which {@code entries} are the newest. {@code held}: how many answers it
     * holds.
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
     * <p>{@code server}: what it's called, e.g. "192.0.2.53 over TLS (abc123.dns.nextdns.io)".
     * {@code sent}: questions sent to it. {@code won}: its answers that were used, and their share.
     * {@code errors}: its error answers, and questions it couldn't answer over a failed connection.
     * {@code timeouts}: questions it didn't answer in time. {@code rejected}: answers that weren't
     * to the question asked. {@code tcp}: questions asked again over TCP for a truncated answer.
     * {@code connections}: over TLS, the connections set up with it and how many failed, e.g. "3 (0
     * failed)"; null for plain DNS. {@code rtt}: its smoothed round trip, e.g. "31 ms".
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
     * <p>{@code server}: the server itself. {@code counters}: queries since startup, by how they
     * were answered. {@code upstreams}: each upstream server.
     */
    public record Diagnostics(
            List<Row> server,
            List<Row> counters,
            List<Row> cache,
            List<Upstream> upstreams) {

    }

}
