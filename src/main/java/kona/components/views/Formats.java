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

import com.google.common.net.InetAddresses;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Locale;

/**
 * How the pages, and the JSON of their views, show numbers: counts with
 * separators, shares, latencies, durations and addresses.
 */
public final class Formats {

    private static final int DNS_PORT = 53;
    private static final int DNS_OVER_TLS_PORT = 853;
    private static final double MICROS_PER_MILLI = 1_000.0;
    private static final double ONE_DECIMAL_BELOW_MILLIS = 10.0;
    private static final double PERCENT = 100.0;
    private static final double ONE_DECIMAL_BELOW_PERCENT = 10.0;
    private static final double TRACE_PERCENT = 0.1;

    private Formats() {
    }

    /**
     * A count with thousands separators: "87,124".
     */
    /* package */ static String count(
            final long count) {
        return String.format(Locale.US, "%,d", count);
    }

    /**
     * A share as a percentage: "0%", "<0.1%", "0.4%", "12%".
     */
    /* package */ static String percent(
            final double fraction) {
        final double percent = fraction * PERCENT;
        if (percent <= 0.0 || Double.isNaN(percent)) {
            return "0%";
        }

        if (percent < TRACE_PERCENT) {
            return "<0.1%";
        }

        return String.format(Locale.US, percent < ONE_DECIMAL_BELOW_PERCENT ? "%.1f%%" : "%.0f%%", percent);
    }

    /**
     * {@code part} of {@code whole} as a percentage, "0%" for nothing at all.
     */
    /* package */ static String share(
            final long part,
            final long whole) {
        return whole == 0 ? "0%" : percent((double) part / whole);
    }

    /**
     * How long a query took: microseconds below a millisecond, as answers from the hosts file and
     * the cache take, then one decimal below 10 ms, else whole milliseconds.
     */
    /* package */ static String latency(
            final long micros) {
        if (micros < MICROS_PER_MILLI) {
            return Math.max(0L, micros) + " µs";
        }

        final double millis = micros / MICROS_PER_MILLI;
        return String.format(Locale.US, millis < ONE_DECIMAL_BELOW_MILLIS ? "%.1f ms" : "%.0f ms", millis);
    }

    /**
     * {@code host:port}, without {@link InetSocketAddress#toString()}'s leading slash, IPv6 in
     * brackets.
     */
    /* package */ static String address(
            final InetSocketAddress address) {
        final String host = address.getAddress() != null
                ? InetAddresses.toAddrString(address.getAddress()) : address.getHostString();
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + address.getPort();
    }

    /**
     * An address, without the port when it's 53: what an upstream is called on the page.
     */
    /* package */ static String server(
            final InetSocketAddress address) {
        return withoutPort(address(address), ":53");
    }

    /**
     * What an upstream is called on the page: its address, then, over TLS, the name its
     * certificate must have, e.g. "192.0.2.53 over TLS (abc123.dns.nextdns.io)" (without the port
     * when it's 853).
     *
     * <p>{@code tlsName}: the name, or null for plain DNS.
     */
    /* package */ static String server(
            final InetSocketAddress address,
            final String tlsName) {
        return tlsName == null ? server(address)
                : withoutPort(address(address), ":853") + " over TLS (" + tlsName + ")";
    }

    /**
     * An upstream server's address, without its port when that's DNS's (53) or DNS over TLS's
     * (853), e.g. "192.0.2.53", "2001:db8::53".
     */
    /* package */ static String upstream(
            final InetSocketAddress address) {
        final int port = address.getPort();
        return port == DNS_PORT || port == DNS_OVER_TLS_PORT ? withoutPort(address(address), ":" + port)
                : address(address);
    }

    /* package */ static String duration(
            final Duration duration) {
        final long seconds = Math.max(0L, duration.getSeconds());
        final long days = seconds / 86_400L;
        final long hours = (seconds % 86_400L) / 3_600L;
        final long minutes = (seconds % 3_600L) / 60L;
        final long secs = seconds % 60L;
        if (days > 0) {
            return String.format(Locale.US, "%dd %02dh %02dm", days, hours, minutes);
        }

        if (hours > 0) {
            return String.format(Locale.US, "%dh %02dm", hours, minutes);
        }

        if (minutes > 0) {
            return String.format(Locale.US, "%dm %02ds", minutes, secs);
        }

        return secs + "s";
    }

    private static String withoutPort(
            final String full,
            final String port) {
        return full.endsWith(port) ? full.substring(0, full.length() - port.length()).replace("[", "")
                .replace("]", "") : full;
    }

}
