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
import com.google.common.collect.Lists;
import com.google.common.net.InetAddresses;
import kona.FakeAnswers;
import kona.FakeUpstream;
import kona.TestDns;
import kona.engine.dns.Message;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.net.Cidr;
import org.junit.jupiter.api.BeforeEach;

import java.net.InetSocketAddress;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * What the resolver's tests share: a resolver without sockets, whose upstream is a fake that
 * records what it's asked and answers when told to, and helpers to ask it and read what it did.
 */
public abstract class AbstractResolverTest {

    protected static final InetSocketAddress LAN_CLIENT = new InetSocketAddress("192.168.77.50", 5353);
    protected static final InetSocketAddress UPSTREAM = new InetSocketAddress("192.0.2.53", 53);
    /**
     * A forwarder Kona believes about who its queries are for, such as a VPN server.
     */
    protected static final InetSocketAddress FORWARDER = new InetSocketAddress("192.168.77.10", 40_000);

    private static final Rules RULES = new Rules(true, true, ImmutableList.of("home.foobar"), ImmutableList.of("lan"),
            true, true, ImmutableList.of("rebind-ok.foobar"));

    protected final List<Asked> asked_;
    protected long now_;
    protected QueryLog log_;
    protected ClientHistory clients_;
    protected RateMeter rate_;
    protected Resolver resolver_;

    protected AbstractResolverTest() {
        asked_ = Lists.newArrayList();
        now_ = 1_000_000L;
    }

    protected record Asked(
            String name,
            int type,
            Request.Edns edns,
            Resolver.Upstream.Callback callback) {

        protected Asked {
            checkNotNull(name, "Name cannot be null.");
            checkNotNull(edns, "EDNS cannot be null.");
            checkNotNull(callback, "Callback cannot be null.");
        }

    }

    protected static final class Captured implements Resolver.Reply {

        private Answer answer_;
        private byte[] relayed_;

        @Override
        public void answer(
                final Answer answer) {
            answer_ = answer;
        }

        @Override
        public void relay(
                final byte[] message) {
            relayed_ = message;
        }

        public Answer getAnswer() {
            return answer_;
        }

        public byte[] getRelayed() {
            return relayed_;
        }

    }

    @BeforeEach
    public void setUp() {
        resolver_ = resolver(false);
    }

    /**
     * A resolver whose cache serves expired answers at once, or only once upstream fails.
     */
    protected Resolver resolver(
            final boolean serveExpired) {
        return resolver(serveExpired, 2, 2);
    }

    /**
     * As {@link #resolver(boolean)}, with at most {@code maxPending} questions waiting on upstream,
     * {@code maxPendingPerClient} of them any one client's.
     */
    protected Resolver resolver(
            final boolean serveExpired,
            final int maxPending,
            final int maxPendingPerClient) {
        log_ = new QueryLog(100);
        clients_ = new ClientHistory();
        rate_ = new RateMeter(0L);
        final Resolver resolver = new Resolver(RULES, 7200L, maxPending, maxPendingPerClient,
                ImmutableList.of(Cidr.parse("192.168.0.0/16")),
                ImmutableList.of(Cidr.parse("192.168.77.10/32")),
                (name, type, dnsClass, rd, z, edns, callback) -> asked_.add(new Asked(name, type, edns, callback)),
                new ResponseCache(100, 0L, 86_400L, false, 0L, 0L, 0L, 86_400_000L, serveExpired, true), log_, rate_,
                clients_, EtcHosts.parse("test", "192.168.77.10 foobar.home.foobar foobar\n0.0.0.0 ads.example.com\n"));
        resolver.setClock(() -> now_);

        return resolver;
    }

    protected static Request request(
            final int id,
            final String name,
            final int type) {
        return request(LAN_CLIENT, id, name, type);
    }

    protected static Request request(
            final InetSocketAddress client,
            final int id,
            final String name,
            final int type) {
        return new Request(client, Request.Transport.UDP, id, 0, 1, name, type, 1, true, 0, null, System.nanoTime());
    }

    protected Captured resolve(
            final Request request) {
        final Captured reply = new Captured();
        resolver_.resolve(request, reply);

        return reply;
    }

    protected static Request ednsRequest(
            final int id,
            final String name,
            final boolean dnssecOk) {
        return new Request(LAN_CLIENT, Request.Transport.UDP, id, 0, 1, name, TestDns.A, 1, true, 0,
                new Request.Edns(4096, dnssecOk, null), System.nanoTime());
    }

    protected static Message upstreamAnswer(
            final String name,
            final String address) throws Exception {
        return upstreamAnswer(name, address, false);
    }

    /**
     * Upstream's answer, with an OPT record of its own if {@code edns}, as one asked with EDNS has.
     */
    protected static Message upstreamAnswer(
            final String name,
            final String address,
            final boolean edns) throws Exception {
        final FakeUpstream.Query query = new FakeUpstream.Query(name, TestDns.A, 1, false, edns, false,
                TestDns.query(1, name, TestDns.A), UPSTREAM);
        return Message.parse(FakeAnswers.answer(query, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, address)), ImmutableList.of()));
    }

    /**
     * The OPT record in what was relayed, or null.
     */
    protected static Message.Record opt(
            final Captured reply) throws Exception {
        return Message.parse(reply.getRelayed()).records().stream()
                .filter(r -> r.type() == TestDns.OPT)
                .findFirst()
                .orElse(null);
    }

    protected static Message servfail(
            final String name) throws Exception {
        return emptyAnswer(name, TestDns.SERVFAIL);
    }

    /**
     * Upstream's answer of {@code rcode} with no records at all: no SOA either, so it can't be cached.
     */
    protected static Message emptyAnswer(
            final String name,
            final int rcode) throws Exception {
        return emptyAnswer(name, rcode, false);
    }

    /**
     * As {@link #emptyAnswer(String, int)}, with the TC bit set if {@code truncated}.
     */
    protected static Message emptyAnswer(
            final String name,
            final int rcode,
            final boolean truncated) throws Exception {
        final FakeUpstream.Query query = new FakeUpstream.Query(name, TestDns.A, 1, false, false, false,
                TestDns.query(1, name, TestDns.A), UPSTREAM);
        return Message.parse(FakeAnswers.answer(query, rcode, truncated, ImmutableList.of(), ImmutableList.of()));
    }

    protected Outcome lastOutcome() {
        final List<QueryLog.QueryEvent> events = log_.all();
        return events.get(events.size() - 1).outcome();
    }

    protected static Request fromSubnet(
            final InetSocketAddress source,
            final String clientSubnet) {
        return new Request(source, Request.Transport.UDP, 1, 0, 1, "foobar.home.foobar", TestDns.A, 1, true, 0,
                new Request.Edns(512, false, InetAddresses.forString(clientSubnet)), System.nanoTime());
    }

    protected QueryLog.QueryEvent lastEvent() {
        return log_.all().get(log_.all().size() - 1);
    }

}
