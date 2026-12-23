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

package kona.engine.dns.resolve;

import com.google.common.collect.ImmutableList;
import com.google.common.net.InetAddresses;
import kona.engine.dns.Names;
import kona.engine.dns.RecordTypes;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.net.Cidr;

import java.net.InetAddress;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Who each query is from, and the record of how it was answered, for {@link Resolver}: counted by
 * how it was answered, in the {@link RateMeter}, in the {@link ClientHistory} if its client is
 * answered at all, and in the {@link QueryLog}.
 *
 * <p>Confined to the event loop.
 */
/* package */ final class QueryRecorder {

    private final List<Cidr> allowed_;
    private final List<Cidr> clientSubnetFrom_;
    private final QueryLog log_;
    private final RateMeter rate_;
    private final ClientHistory clients_;
    private final LongSupplier clock_;

    private final long[] outcomes_;

    /**
     * A recorder for queries answered for {@code allowed}, counting those from a forwarder in
     * {@code clientSubnetFrom} as from the address in their Client Subnet option, at the times
     * {@code clock} gives.
     */
    /* package */ QueryRecorder(
            final List<Cidr> allowed,
            final List<Cidr> clientSubnetFrom,
            final QueryLog log,
            final RateMeter rate,
            final ClientHistory clients,
            final LongSupplier clock) {
        outcomes_ = new long[Outcome.values().length];

        allowed_ = ImmutableList.copyOf(allowed);
        clientSubnetFrom_ = ImmutableList.copyOf(clientSubnetFrom);
        log_ = log;
        rate_ = rate;
        clients_ = clients;
        clock_ = clock;
    }

    /**
     * Whether queries from {@code address} are answered.
     */
    /* package */ boolean isAllowed(
            final InetAddress address) {
        return allowed_.stream().anyMatch(cidr -> cidr.contains(address));
    }

    /**
     * Whether {@code address} is a forwarder trusted with Client Subnet options.
     */
    /* package */ boolean isForwarder(
            final InetAddress address) {
        return clientSubnetFrom_.stream().anyMatch(cidr -> cidr.contains(address));
    }

    /**
     * Who a query is from: the address in its Client Subnet option when it comes from a forwarder
     * trusted with one, else where it came from.
     */
    /* package */ InetAddress clientOf(
            final Request request) {
        final InetAddress source = request.client().getAddress();
        final Request.Edns edns = request.edns();
        if (edns != null && edns.clientSubnet() != null && isForwarder(source)) {
            return edns.clientSubnet();
        }

        return source;
    }

    /**
     * Counts and logs {@code request}, answered as {@code outcome} with {@code rcode} (a name) and
     * {@code answers}, by {@code upstream} (or null), for the reason {@code detail} (or null).
     */
    /* package */ void record(
            final Request request,
            final Outcome outcome,
            final String rcode,
            final List<String> answers,
            final String upstream,
            final String detail) {
        outcomes_[outcome.ordinal()]++;
        final long now = clock_.getAsLong();
        final Instant at = Instant.now();
        final long micros = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - request.startNanos());
        final String client = InetAddresses.toAddrString(clientOf(request));
        rate_.add(now, outcome);
        if (outcome == Outcome.FORWARDED && upstream != null) {
            rate_.upstreamLatency(now, micros);
        }

        // Only clients that are answered: anyone else could fill it with forged addresses.
        final InetAddress clientAddress = request.client().getAddress();
        if (isAllowed(clientAddress)) {
            clients_.add(now, at, client, outcome);
        }

        final String name = request.name() == null ? "" : Names.normalize(request.name());
        final String transport = request.transport().name();
        log_.add(new QueryLog.Query(at, client, transport,
                name.isEmpty() && request.name() != null ? "." : name, RecordTypes.name(request.type()), outcome,
                rcode, answers, upstream, micros, detail));
    }

    /**
     * Queries counted by how they were answered, in {@link Outcome}'s order.
     */
    /* package */ List<Long> outcomes() {
        return Arrays.stream(outcomes_).boxed().collect(ImmutableList.toImmutableList());
    }

}
