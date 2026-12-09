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

package kona.engine.dns.resolve;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.google.common.net.InetAddresses;
import kona.FakeUpstream;
import kona.TestDns;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.net.Cidr;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The resolver's decisions, without sockets: a fake upstream that records what it's asked and
 * answers when told to.
 */
public final class ResolverTest {

    private static final Rules RULES = new Rules(true, true, ImmutableList.of("home.foobar"), ImmutableList.of("lan"),
            true, true, ImmutableList.of("rebind-ok.foobar"));
    private static final InetSocketAddress LAN_CLIENT = new InetSocketAddress("192.168.77.50", 5353);
    private static final InetSocketAddress UPSTREAM = new InetSocketAddress("192.0.2.53", 53);
    /**
     * A forwarder Kona believes about who its queries are for, such as a VPN server.
     */
    private static final InetSocketAddress FORWARDER = new InetSocketAddress("192.168.77.10", 40_000);

    private final List<Asked> asked_ = Lists.newArrayList();
    private long now_ = 1_000_000L;
    private QueryLog log_;
    private ClientHistory clients_;
    private RateMeter rate_;
    private Resolver resolver_;

    private record Asked(
            String name,
            int type,
            Request.Edns edns,
            Resolver.Upstream.Callback callback) {

    }

    private static final class Captured implements Resolver.Reply {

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

    }

    @BeforeEach
    public void setUp() {
        resolver_ = resolver(false);
    }

    /**
     * A resolver whose cache serves expired answers at once, or only once upstream fails.
     */
    private Resolver resolver(
            final boolean serveExpired) {
        log_ = new QueryLog(100);
        clients_ = new ClientHistory();
        rate_ = new RateMeter(0L);
        final Resolver resolver = new Resolver(RULES, 7200L, 2, ImmutableList.of(Cidr.parse("192.168.0.0/16")),
                ImmutableList.of(Cidr.parse("192.168.77.10/32")),
                (name, type, dnsClass, rd, z, edns, callback) -> asked_.add(new Asked(name, type, edns, callback)),
                new ResponseCache(100, 0L, 86_400L, false, 0L, 0L, 0L, 86_400_000L, serveExpired, true), log_, rate_,
                clients_, EtcHosts.parse("test", "192.168.77.10 foobar.home.foobar foobar\n0.0.0.0 ads.example.com\n"));
        resolver.setClock(() -> now_);
        return resolver;
    }

    private static Request request(
            final int id,
            final String name,
            final int type) {
        return new Request(LAN_CLIENT, Request.Transport.UDP, id, 0, 1, name, type, 1, true, 0, null,
                System.nanoTime());
    }

    private Captured resolve(
            final Request request) {
        final Captured reply = new Captured();
        resolver_.resolve(request, reply);
        return reply;
    }

    private static Request ednsRequest(
            final int id,
            final String name,
            final boolean dnssecOk) {
        return new Request(LAN_CLIENT, Request.Transport.UDP, id, 0, 1, name, TestDns.A, 1, true, 0,
                new Request.Edns(4096, dnssecOk, null), System.nanoTime());
    }

    private static Message upstreamAnswer(
            final String name,
            final String address) throws Exception {
        return upstreamAnswer(name, address, false);
    }

    /**
     * Upstream's answer, with an OPT record of its own if {@code edns}, as one asked with EDNS has.
     */
    private static Message upstreamAnswer(
            final String name,
            final String address,
            final boolean edns) throws Exception {
        final FakeUpstream.Query query = new FakeUpstream.Query(name, TestDns.A, 1, false, edns, false,
                TestDns.query(1, name, TestDns.A), UPSTREAM);
        return Message.parse(FakeUpstream.answer(query, TestDns.NOERROR, false,
                ImmutableList.of(FakeUpstream.ipv4(300, address)), ImmutableList.of()));
    }

    /**
     * The OPT record in what was relayed, or null.
     */
    private static Message.Record opt(
            final Captured reply) throws Exception {
        return Message.parse(reply.relayed_).records().stream()
                .filter(r -> r.type() == TestDns.OPT)
                .findFirst()
                .orElse(null);
    }

    private static Message servfail(
            final String name) throws Exception {
        final FakeUpstream.Query query = new FakeUpstream.Query(name, TestDns.A, 1, false, false, false,
                TestDns.query(1, name, TestDns.A), UPSTREAM);
        return Message.parse(FakeUpstream.answer(query, TestDns.SERVFAIL, false, ImmutableList.of(),
                ImmutableList.of()));
    }

    private Outcome lastOutcome() {
        final List<QueryLog.QueryEvent> events = log_.all();
        return events.get(events.size() - 1).outcome();
    }

    @Test
    public void answersFromTheHostsFileFirst() {
        final Captured reply = resolve(request(1, "Foobar.home.foobar", TestDns.A));
        assertEquals(TestDns.NOERROR, reply.answer_.rcode());
        assertTrue(reply.answer_.authoritative());
        assertEquals("192.168.77.10", reply.answer_.records().get(0).address().getHostAddress());
        assertEquals(7200L, reply.answer_.records().get(0).ttl());
        assertEquals(Outcome.HOSTS, lastOutcome());
        assertEquals(Outcome.BLOCKED, resolver_.local("ads.example.com", TestDns.AAAA).orElseThrow().outcome());
        assertTrue(asked_.isEmpty());
    }

    @Test
    public void limitsHowManyQueriesWaitOnOneQuestion() throws Exception {
        final List<Captured> waiting = Lists.newArrayList();
        for (int i = 0; i < Resolver.MAX_WAITING; i++) {
            waiting.add(resolve(request(i, "slow.example.com", TestDns.A)));
        }
        final Captured onePastTheLimit = resolve(request(1_000, "slow.example.com", TestDns.A));
        assertEquals(Rcodes.SERVFAIL, onePastTheLimit.answer_.rcode());
        assertEquals(Outcome.FAILED, lastOutcome());
        assertEquals(1, asked_.size());
        asked_.get(0).callback().answered(upstreamAnswer("slow.example.com", "192.0.2.9"), UPSTREAM);
        for (final Captured reply : waiting) {
            assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.9")),
                    Message.parse(reply.relayed_).addresses());
        }
    }

    @Test
    public void sharesOneUpstreamQuestionAmongClientsAndRelaysToEach() throws Exception {
        final Captured first = resolve(request(1, "Shared.Example.com", TestDns.A));
        final Captured second = resolve(request(2, "shared.example.COM", TestDns.A));
        assertEquals(1, asked_.size());
        assertEquals("shared.example.com", asked_.get(0).name());
        asked_.get(0).callback().answered(upstreamAnswer("shared.example.com", "192.0.2.5"), UPSTREAM);
        final Message one = Message.parse(first.relayed_);
        final Message two = Message.parse(second.relayed_);
        assertEquals(1, one.id());
        assertEquals(2, two.id());
        assertEquals("Shared", new String(first.relayed_, 13, 6, StandardCharsets.US_ASCII));
        assertEquals("shared", new String(second.relayed_, 13, 6, StandardCharsets.US_ASCII));
        // And then from the cache.
        final Captured third = resolve(request(3, "shared.example.com", TestDns.A));
        assertEquals(3, Message.parse(third.relayed_).id());
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(1, asked_.size());
    }

    @Test
    public void answersServfailPastTheLimitOfQuestionsWaiting() {
        resolve(request(1, "one.example.com", TestDns.A));
        resolve(request(2, "two.example.com", TestDns.A));
        final Captured third = resolve(request(3, "three.example.com", TestDns.A));
        assertEquals(TestDns.SERVFAIL, third.answer_.rcode());
        assertEquals(Outcome.FAILED, lastOutcome());
        asked_.get(0).callback().failed("no answer");
        assertEquals(Outcome.FAILED, lastOutcome());
        assertEquals(1, resolver_.counters().pending());
    }

    @Test
    public void dropsPrivateAddressesFromUpstreamUnlessAllowed() throws Exception {
        final Captured rebind = resolve(request(1, "evil.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("evil.example.com", "10.0.0.5"), UPSTREAM);
        assertEquals(0, rebind.answer_.records().size());
        assertNull(rebind.relayed_);
        assertEquals(Outcome.REBIND, lastOutcome());

        final Captured localhost = resolve(request(2, "local.example.com", TestDns.A));
        asked_.get(1).callback().answered(upstreamAnswer("local.example.com", "127.0.0.1"), UPSTREAM);
        assertTrue(localhost.relayed_ != null, "rebind-localhost-ok");

        final Captured ok = resolve(request(3, "nas.rebind-ok.foobar", TestDns.A));
        asked_.get(2).callback().answered(upstreamAnswer("nas.rebind-ok.foobar", "192.168.77.5"), UPSTREAM);
        assertTrue(ok.relayed_ != null, "rebind-domain-ok");
    }

    @Test
    public void cachesWhatUpstreamBlocksAndDropsItAgainOnEveryHit() throws Exception {
        // NextDNS blocks a name by answering 0.0.0.0: blocked upstream, and kept, so the next
        // query for it is answered (dropped) here without asking again.
        final Captured first = resolve(request(1, "tracker.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("tracker.example.com", "0.0.0.0"), UPSTREAM);
        assertEquals(Rcodes.NOERROR, first.answer_.rcode());
        assertEquals(0, first.answer_.records().size());
        assertEquals(Outcome.BLOCKED_UPSTREAM, lastOutcome());

        final Captured second = resolve(request(2, "Tracker.Example.com", TestDns.A));
        assertEquals(1, asked_.size(), "not asked again");
        assertEquals(0, second.answer_.records().size());
        assertNull(second.relayed_, "never the cached 0.0.0.0 itself");
        assertEquals(Outcome.BLOCKED_UPSTREAM, lastOutcome());
        final String detail = log_.all().get(log_.all().size() - 1).detail();
        assertTrue(detail.endsWith("(cached)"), detail);
        assertEquals(1L, resolver_.counters().blockedFromCache());
        assertEquals(Outcome.BLOCKED_UPSTREAM, resolver_.preview("tracker.example.com", TestDns.A).outcome());

        // A rebinding answer is kept and dropped again the same way.
        resolve(request(3, "evil.example.com", TestDns.A));
        asked_.get(1).callback().answered(upstreamAnswer("evil.example.com", "10.0.0.5"), UPSTREAM);
        final Captured again = resolve(request(4, "evil.example.com", TestDns.A));
        assertEquals(2, asked_.size());
        assertEquals(0, again.answer_.records().size());
        assertNull(again.relayed_);
        assertEquals(Outcome.REBIND, lastOutcome());
        assertEquals(2L, resolver_.counters().blockedFromCache());
    }

    @Test
    public void keepsEachAllowedClientsHistoryButNoOneElses() {
        resolve(request(1, "foobar.home.foobar", TestDns.A));
        resolve(new Request(new InetSocketAddress("203.0.113.9", 5353), Request.Transport.UDP, 2, 0, 1,
                "foobar.home.foobar", TestDns.A, 1, true, 0, null, System.nanoTime()));
        assertEquals(1, clients_.size(), "not the client outside the allowed networks");
        assertEquals(1L, clients_.snapshot(0L, "192.168.77.50").orElseThrow().here());
    }

    /**
     * A VPN server sends every device's DNS from its own address, naming the device in an EDNS
     * Client Subnet option: from a forwarder in client-subnet-from, the query counts as that
     * device's, in the query log and the clients' history.
     */
    @Test
    public void countsATrustedForwardersQueriesAsTheClientItNames() {
        final Captured reply = resolve(fromSubnet(FORWARDER, "10.77.0.2"));
        assertNotNull(reply.answer_, "answered, back to the forwarder");
        assertEquals("10.77.0.2", lastEvent().client());
        assertEquals(1L, clients_.snapshot(0L, "10.77.0.2").orElseThrow().here());
        assertTrue(clients_.snapshot(0L, "192.168.77.10").isEmpty(), "not the forwarder itself");
    }

    @Test
    public void ignoresAClientSubnetFromAnyoneElse() {
        resolve(fromSubnet(LAN_CLIENT, "10.77.0.2"));
        assertEquals("192.168.77.50", lastEvent().client(), "a LAN device can't pass for another");
        assertTrue(clients_.snapshot(0L, "10.77.0.2").isEmpty());
    }

    @Test
    public void clientSubnetDoesntGetAnOutsiderAnswered() {
        final Captured reply = resolve(fromSubnet(new InetSocketAddress("203.0.113.9", 5353), "192.168.77.50"));
        assertNull(reply.answer_, "the allow list is checked against where the query came from");
        assertNull(reply.relayed_);
        assertEquals("203.0.113.9", lastEvent().client());
    }

    private static Request fromSubnet(
            final InetSocketAddress source,
            final String clientSubnet) {
        return new Request(source, Request.Transport.UDP, 1, 0, 1, "foobar.home.foobar", TestDns.A, 1, true, 0,
                new Request.Edns(512, false, InetAddresses.forString(clientSubnet)), System.nanoTime());
    }

    private QueryLog.QueryEvent lastEvent() {
        return log_.all().get(log_.all().size() - 1);
    }

    @Test
    public void ignoresClientsOutsideTheAllowedNetworks() {
        final Captured reply = new Captured();
        resolver_.resolve(new Request(new InetSocketAddress("203.0.113.9", 5353), Request.Transport.UDP, 1, 0, 1,
                "example.com", TestDns.A, 1, true, 0, null, System.nanoTime()), reply);
        assertNull(reply.answer_);
        assertNull(reply.relayed_);
        assertEquals(Outcome.REFUSED, lastOutcome());
        assertTrue(asked_.isEmpty());
    }

    /**
     * bogus-priv keeps the whole of a private range's reverse tree here, as RFC 6303 has it: not
     * only an address's own name, but DNS-SD's questions under a network's.
     */
    @Test
    public void keepsPrivateReverseNamesHere() {
        final Resolver.Local dnsSd =
                resolver_.local("lb._dns-sd._udp.208.195.1.10.in-addr.arpa", TestDns.PTR).orElseThrow();
        assertEquals(Outcome.LOCAL, dnsSd.outcome());
        assertEquals(TestDns.NXDOMAIN, dnsSd.answer().rcode());
        assertEquals(TestDns.NXDOMAIN,
                resolver_.local("5.0.0.10.in-addr.arpa", TestDns.PTR).orElseThrow().answer().rcode());
        // The LAN's network has the hosts file's addresses in it: it exists, with no records.
        final Resolver.Local lan = resolver_.local("77.168.192.in-addr.arpa", TestDns.PTR).orElseThrow();
        assertEquals(TestDns.NOERROR, lan.answer().rcode());
        assertTrue(lan.answer().records().isEmpty());
        // Public networks' names go upstream.
        assertTrue(resolver_.local("lb._dns-sd._udp.0.0.51.198.in-addr.arpa", TestDns.PTR).isEmpty());
        assertTrue(resolver_.local("192.in-addr.arpa", TestDns.PTR).isEmpty());
    }

    @Test
    public void previewsWithoutCounting() {
        assertEquals(Outcome.HOSTS, resolver_.preview("foobar", TestDns.A).outcome());
        assertEquals(Outcome.LOCAL, resolver_.preview("printer", TestDns.A).outcome(), "domain-needed");
        assertEquals(Outcome.FORWARDED, resolver_.preview("example.com", TestDns.A).outcome());
        assertEquals(0L, resolver_.counters().queries());
        assertTrue(asked_.isEmpty());
    }

    @Test
    public void servesAnExpiredAnswerWhenUpstreamFailsThenAtOnceForAWhile() throws Exception {
        resolve(request(1, "stale.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("stale.example.com", "192.0.2.20"), UPSTREAM);
        // Expired (TTL 300 s), and upstream doesn't answer.
        now_ += 301_000L;
        final Captured waited = resolve(request(2, "stale.example.com", TestDns.A));
        assertEquals(2, asked_.size(), "asked again first");
        assertNull(waited.relayed_);
        asked_.get(1).callback().failed("no answer from upstream in 3000 ms");
        final Message stale = Message.parse(waited.relayed_);
        assertEquals(2, stale.id());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.20")), stale.addresses());
        assertEquals(ResponseCache.STALE_TTL_SECONDS, stale.minTtl().getAsLong());
        assertEquals(Outcome.STALE, lastOutcome());

        // Moments later: at once, without asking upstream again.
        now_ += 10_000L;
        final Captured atOnce = resolve(request(3, "stale.example.com", TestDns.A));
        assertEquals(3, Message.parse(atOnce.relayed_).id());
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals(2, asked_.size());

        // Once the failure is older than the recheck time, upstream is asked again, and its answer wins.
        now_ += ResponseCache.FAILURE_RECHECK_MILLIS;
        final Captured fresh = resolve(request(4, "stale.example.com", TestDns.A));
        assertEquals(3, asked_.size());
        asked_.get(2).callback().answered(upstreamAnswer("stale.example.com", "192.0.2.21"), UPSTREAM);
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.21")),
                Message.parse(fresh.relayed_).addresses());
        assertEquals(Outcome.FORWARDED, lastOutcome());
    }

    @Test
    public void servesAnExpiredAnswerForServfailButServfailWithoutOne() throws Exception {
        resolve(request(1, "flaky.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("flaky.example.com", "192.0.2.22"), UPSTREAM);
        now_ += 301_000L;
        final Captured kept = resolve(request(2, "flaky.example.com", TestDns.A));
        asked_.get(1).callback().answered(servfail("flaky.example.com"), UPSTREAM);
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.22")), Message.parse(kept.relayed_).addresses());
        assertEquals(Outcome.STALE, lastOutcome());

        // Never cached: SERVFAIL is passed on as before.
        final Captured none = resolve(request(3, "never.example.com", TestDns.A));
        asked_.get(2).callback().answered(servfail("never.example.com"), UPSTREAM);
        assertEquals(Rcodes.SERVFAIL, Message.parse(none.relayed_).rcode());
        asked_.clear();
        final Captured failed = resolve(request(4, "never.example.com", TestDns.A));
        asked_.get(0).callback().failed("no answer from upstream in 3000 ms");
        assertEquals(Rcodes.SERVFAIL, failed.answer_.rcode());
        assertEquals(Outcome.FAILED, lastOutcome());
    }

    @Test
    public void dropsAnExpiredBlockAgainWhenServingItStale() throws Exception {
        resolve(request(1, "tracker.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("tracker.example.com", "0.0.0.0"), UPSTREAM);
        now_ += 301_000L;
        final Captured reply = resolve(request(2, "tracker.example.com", TestDns.A));
        asked_.get(1).callback().failed("no answer from upstream in 3000 ms");
        assertNull(reply.relayed_);
        assertEquals(Rcodes.NOERROR, reply.answer_.rcode());
        assertTrue(reply.answer_.records().isEmpty());
        assertEquals(Outcome.BLOCKED_UPSTREAM, lastOutcome());
    }

    @Test
    public void refreshesAnAnswerInUseBeforeItExpires() throws Exception {
        resolve(request(1, "busy.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("busy.example.com", "192.0.2.30"), UPSTREAM);
        now_ += 200_000L;
        resolve(request(2, "busy.example.com", TestDns.A));
        assertEquals(1, asked_.size(), "not yet in the last tenth of its 300 s");

        now_ += 71_000L;
        final Captured hit = resolve(request(3, "busy.example.com", TestDns.A));
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.30")), Message.parse(hit.relayed_).addresses());
        assertEquals(2, asked_.size(), "refreshed ahead of time");
        assertEquals("busy.example.com", asked_.get(1).name());
        assertEquals(1L, resolver_.counters().prefetched());
        resolve(request(4, "busy.example.com", TestDns.A));
        assertEquals(2, asked_.size(), "once");

        asked_.get(1).callback().answered(upstreamAnswer("busy.example.com", "192.0.2.31"), UPSTREAM);
        now_ += 60_000L;
        final Captured refreshed = resolve(request(5, "busy.example.com", TestDns.A));
        assertEquals(Outcome.CACHED, lastOutcome(), "past the first answer's expiry, still from the cache");
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.31")),
                Message.parse(refreshed.relayed_).addresses());
        assertEquals(0, resolver_.counters().pending());
    }

    @Test
    public void clientsAskingOnceItExpiresWaitOnTheRefresh() throws Exception {
        resolve(request(1, "slowrefresh.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("slowrefresh.example.com", "192.0.2.40"), UPSTREAM);
        now_ += 280_000L;
        resolve(request(2, "slowrefresh.example.com", TestDns.A));
        assertEquals(2, asked_.size());
        now_ += 21_000L;
        final Captured waiting = resolve(request(3, "slowrefresh.example.com", TestDns.A));
        assertEquals(2, asked_.size(), "joins the refresh");
        asked_.get(1).callback().answered(upstreamAnswer("slowrefresh.example.com", "192.0.2.41"), UPSTREAM);
        assertEquals(3, Message.parse(waiting.relayed_).id());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.41")),
                Message.parse(waiting.relayed_).addresses());
    }

    @Test
    public void keepsServingTheCachedAnswerWhenARefreshFailsThenServesItStale() throws Exception {
        resolve(request(1, "keep.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("keep.example.com", "192.0.2.50"), UPSTREAM);

        // A refresh that gets SERVFAIL, before the answer expires: the answer stays.
        now_ += 271_000L;
        resolve(request(2, "keep.example.com", TestDns.A));
        assertEquals(2, asked_.size());
        asked_.get(1).callback().answered(servfail("keep.example.com"), UPSTREAM);
        now_ += 10_000L;
        final Captured afterServfail = resolve(request(3, "keep.example.com", TestDns.A));
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.50")),
                Message.parse(afterServfail.relayed_).addresses());

        // Once it expires it's asked for again; then a refresh of the new answer times out: it stays too.
        now_ += 20_000L;
        final Captured expired = resolve(request(4, "keep.example.com", TestDns.A));
        assertEquals(3, asked_.size(), "expired: asked again");
        asked_.get(2).callback().answered(upstreamAnswer("keep.example.com", "192.0.2.51"), UPSTREAM);
        assertEquals(Outcome.FORWARDED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.51")),
                Message.parse(expired.relayed_).addresses());
        now_ += 271_000L;
        resolve(request(5, "keep.example.com", TestDns.A));
        assertEquals(4, asked_.size(), "refreshed ahead of time");
        asked_.get(3).callback().failed("no answer from upstream in 3000 ms");
        now_ += 10_000L;
        final Captured afterTimeout = resolve(request(6, "keep.example.com", TestDns.A));
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.51")),
                Message.parse(afterTimeout.relayed_).addresses());

        // Expired, with upstream still failing: served stale.
        now_ += 20_000L;
        final Captured stale = resolve(request(7, "keep.example.com", TestDns.A));
        assertEquals(5, asked_.size());
        asked_.get(4).callback().failed("no answer from upstream in 3000 ms");
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.51")),
                Message.parse(stale.relayed_).addresses());
    }

    @Test
    public void asksWithEdnsAndCachesOneCopyForClientsWithEdnsAndWithout() throws Exception {
        final Captured plain = resolve(request(1, "shared.example.com", TestDns.A));
        assertEquals(1, asked_.size());
        assertNotNull(asked_.get(0).edns(), "upstream is asked with EDNS though the client sent none");
        assertFalse(asked_.get(0).edns().dnssecOk());
        asked_.get(0).callback().answered(upstreamAnswer("shared.example.com", "192.0.2.5", true), UPSTREAM);
        assertNull(opt(plain), "no OPT record for a client that sent none");

        final Captured edns = resolve(ednsRequest(2, "shared.example.com", false));
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(1, asked_.size(), "the same copy");
        final Message.Record opt = opt(edns);
        assertNotNull(opt, "Kona's own OPT record");
        assertEquals(Message.MAX_UDP_PAYLOAD, opt.dnsClass());
        assertEquals(0L, opt.ttl(), "no DO bit, none asked for");
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.5")),
                Message.parse(edns.relayed_).addresses());
        assertNull(opt(resolve(request(3, "shared.example.com", TestDns.A))));

        // DNSSEC records are another answer, asked for with the DO bit, which the OPT record echoes.
        final Captured dnssec = resolve(ednsRequest(4, "shared.example.com", true));
        assertEquals(2, asked_.size());
        assertTrue(asked_.get(1).edns().dnssecOk());
        asked_.get(1).callback().answered(upstreamAnswer("shared.example.com", "192.0.2.5", true), UPSTREAM);
        assertEquals(0x8000L, opt(dnssec).ttl());
    }

    @Test
    public void servesAnExpiredAnswerAtOnceAndRefreshesItBehind() throws Exception {
        resolver_ = resolver(true);
        resolve(request(1, "old.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("old.example.com", "192.0.2.60"), UPSTREAM);
        now_ += 301_000L;

        final Captured expired = resolve(request(2, "old.example.com", TestDns.A));
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals("served at once, refreshing from upstream",
                log_.all().get(log_.all().size() - 1).detail().replace("expired answer: ", ""));
        final Message served = Message.parse(expired.relayed_);
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.60")), served.addresses());
        assertEquals(ResponseCache.STALE_TTL_SECONDS, served.minTtl().getAsLong());
        assertEquals(2, asked_.size(), "asked again behind it");

        // Asked again meanwhile: served at once too, without asking twice.
        resolve(request(3, "old.example.com", TestDns.A));
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals(2, asked_.size());
        assertEquals(Outcome.STALE, resolver_.preview("old.example.com", TestDns.A).outcome());

        asked_.get(1).callback().answered(upstreamAnswer("old.example.com", "192.0.2.61"), UPSTREAM);
        final Captured fresh = resolve(request(4, "old.example.com", TestDns.A));
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.61")),
                Message.parse(fresh.relayed_).addresses());
        assertEquals(1L, resolver_.counters().expiredRefreshed());
        assertEquals(Outcome.CACHED, resolver_.preview("old.example.com", TestDns.A).outcome(), "fresh again");
    }

    @Test
    public void asksUpstreamForAnExpiredAnswerWithoutServeExpired() throws Exception {
        resolve(request(1, "old.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("old.example.com", "192.0.2.60"), UPSTREAM);
        now_ += 301_000L;
        final Captured waiting = resolve(request(2, "old.example.com", TestDns.A));
        assertNull(waiting.relayed_, "waits on upstream");
        assertEquals(2, asked_.size());
        assertEquals(Outcome.FORWARDED, resolver_.preview("old.example.com", TestDns.A).outcome());
    }

    @Test
    public void countsQueriesAnsweredFromTheCacheByUpstreamAndFromTheHostsFile() throws Exception {
        resolve(request(1, "counted.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("counted.example.com", "192.0.2.70"), UPSTREAM);
        resolve(request(2, "counted.example.com", TestDns.A));
        resolve(request(3, "counted.example.com", TestDns.A));
        resolve(request(4, "foobar.home.foobar", TestDns.A));
        // Blocked in the hosts file: none of them.
        resolve(request(5, "ads.example.com", TestDns.A));
        final RateMeter.Day day = rate_.day(now_);
        assertEquals(2L, day.fromCache().get(RateMeter.DAY_MINUTES - 1));
        assertEquals(1L, day.fromUpstream().get(RateMeter.DAY_MINUTES - 1));
        assertEquals(1L, day.fromHosts().get(RateMeter.DAY_MINUTES - 1));
    }

}
