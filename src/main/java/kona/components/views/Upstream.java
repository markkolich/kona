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

import javax.annotation.Nullable;

import static com.google.common.base.Preconditions.checkNotNull;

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
        @Nullable String connections,
        String rtt) {

    public Upstream {
        checkNotNull(server, "Server cannot be null.");
        checkNotNull(sent, "Sent cannot be null.");
        checkNotNull(won, "Won cannot be null.");
        checkNotNull(errors, "Errors cannot be null.");
        checkNotNull(timeouts, "Timeouts cannot be null.");
        checkNotNull(rejected, "Rejected cannot be null.");
        checkNotNull(tcp, "TCP cannot be null.");
        checkNotNull(rtt, "RTT cannot be null.");
    }

}
