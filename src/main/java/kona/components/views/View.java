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
 * The pages' records, as {@code /api/v1} serves them and the Vue front end draws them, as in
 * Espresso. Values come formatted for display, so the front end does no date or number math; the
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
     * The overview.
     *
     * @param tiles the headline numbers
     * @param recent the newest queries
     * @param window what the top lists cover, "the last 10,000 queries"
     * @param topNames the names asked about most
     * @param topBlocked the blocked names asked about most
     * @param topClients the clients that ask most
     * @param warnings anything wrong, e.g. a hosts file that couldn't be read
     */
    public record Overview(
            List<Tile> tiles,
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
     * One upstream server's counts.
     */
    public record Upstream(
            String server,
            String sent,
            String won,
            String errors,
            String timeouts,
            String rejected,
            String tcp,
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
