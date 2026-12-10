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

package kona.engine.metrics;

/**
 * How Kona answered a query.
 */
public enum Outcome {

    /**
     * From the hosts file.
     */
    HOSTS("hosts", "hosts file", Series.HERE),

    /**
     * From the hosts file, which points the name at 0.0.0.0 or ::.
     */
    BLOCKED("blocked", "blocked", Series.BLOCKED),

    /**
     * Not found, without asking upstream: a name in a local domain that isn't in the hosts file, a
     * plain name, or a reverse lookup of a private address (dnsmasq's local=, domain-needed and
     * bogus-priv).
     */
    LOCAL("local", "not sent upstream", Series.HERE),

    /**
     * From the cache.
     */
    CACHED("cached", "cached", Series.HERE),

    /**
     * From the cache, expired (RFC 8767): upstream failed the question, so its last answer was
     * served stale; or, with the cache's serve-expired, served while it's refreshed from upstream.
     */
    STALE("stale", "stale", Series.HERE),

    /**
     * Upstream's answer.
     */
    FORWARDED("forwarded", "forwarded", Series.UPSTREAM),

    /**
     * Upstream answered 0.0.0.0 or ::, as NextDNS answers names it blocks; passed on as no records
     * (dnsmasq's stop-dns-rebind).
     */
    BLOCKED_UPSTREAM("blocked-upstream", "blocked upstream", Series.BLOCKED),

    /**
     * Upstream answered a private address for a public name, which is how DNS rebinding attacks
     * reach into a home network: passed on as no records.
     */
    REBIND("rebind", "rebind blocked", Series.UPSTREAM),

    /**
     * No answer from upstream in time, or none Kona could use: SERVFAIL.
     */
    FAILED("failed", "failed", Series.UPSTREAM),

    /**
     * Not a query Kona answers: malformed, a zone transfer, another opcode or class, or from a
     * network that isn't allowed.
     */
    REFUSED("refused", "refused", Series.HERE);

    /**
     * Where the live chart counts an outcome: answered here, by upstream, or blocked.
     */
    public enum Series {
        HERE,
        UPSTREAM,
        BLOCKED
    }

    private final String id_;
    private final String label_;
    private final Series series_;

    Outcome(
            final String id,
            final String label,
            final Series series) {
        id_ = id;
        label_ = label;
        series_ = series;
    }

    /**
     * Its name in the API and the page's styles: "hosts", "blocked-upstream", ...
     */
    public String getId() {
        return id_;
    }

    /**
     * Its name on the page: "hosts file", "blocked upstream", ...
     */
    public String getLabel() {
        return label_;
    }

    public Series getSeries() {
        return series_;
    }

}
