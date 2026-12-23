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
import kona.TestDns;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.metrics.Outcome;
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
 * What the resolver does with the questions it asks upstream, without sockets: one question shared
 * by the clients asking it, and its limits; answers dropped as rebinding or blocked upstream; the
 * cache, stale answers and refreshes ahead of time; and EDNS.
 */
public final class UpstreamResolverTest extends AbstractResolverTest {

    @Test
    public void limitsHowManyQueriesWaitOnOneQuestionTest() throws Exception {
        final List<Captured> waiting = Lists.newArrayList();
        for (int i = 0; i < Resolver.MAX_WAITING; i++) {
            waiting.add(resolve(request(i, "slow.example.com", TestDns.A)));
        }

        final Captured onePastTheLimit = resolve(request(1_000, "slow.example.com", TestDns.A));
        assertEquals(Rcodes.SERVFAIL, onePastTheLimit.getAnswer().rcode());
        assertEquals(Outcome.FAILED, lastOutcome());
        assertEquals(1, asked_.size());
        asked_.get(0).callback().answered(upstreamAnswer("slow.example.com", "192.0.2.9"), UPSTREAM);
        for (final Captured reply : waiting) {
            assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.9")),
                    Message.parse(reply.getRelayed()).addresses());
        }
    }

    @Test
    public void sharesOneUpstreamQuestionAmongClientsAndRelaysToEachTest() throws Exception {
        final Captured first = resolve(request(1, "Shared.Example.com", TestDns.A));
        final Captured second = resolve(request(2, "shared.example.COM", TestDns.A));
        assertEquals(1, asked_.size());
        assertEquals("shared.example.com", asked_.get(0).name());
        asked_.get(0).callback().answered(upstreamAnswer("shared.example.com", "192.0.2.5"), UPSTREAM);
        final Message one = Message.parse(first.getRelayed());
        final Message two = Message.parse(second.getRelayed());
        assertEquals(1, one.id());
        assertEquals(2, two.id());
        assertEquals("Shared", new String(first.getRelayed(), 13, 6, StandardCharsets.US_ASCII));
        assertEquals("shared", new String(second.getRelayed(), 13, 6, StandardCharsets.US_ASCII));

        // And then from the cache.
        final Captured third = resolve(request(3, "shared.example.com", TestDns.A));
        assertEquals(3, Message.parse(third.getRelayed()).id());
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(1, asked_.size());
    }

    @Test
    public void answersServfailPastTheLimitOfQuestionsWaitingTest() {
        resolve(request(1, "one.example.com", TestDns.A));
        resolve(request(2, "two.example.com", TestDns.A));
        final Captured third = resolve(request(3, "three.example.com", TestDns.A));
        assertEquals(TestDns.SERVFAIL, third.getAnswer().rcode());
        assertEquals(Outcome.FAILED, lastOutcome());
        asked_.get(0).callback().failed("no answer");
        assertEquals(Outcome.FAILED, lastOutcome());
        assertEquals(1, resolver_.counters().pending());
    }

    @Test
    public void limitsHowManyQuestionsWaitingOnUpstreamOneClientAskedTest() throws Exception {
        resolver_ = resolver(false, 8, 2);
        final InetSocketAddress other = new InetSocketAddress("192.168.77.51", 5353);
        resolve(request(1, "one.example.com", TestDns.A));
        resolve(request(2, "two.example.com", TestDns.A));

        // Past its share: SERVFAIL at once, not asked.
        final Captured third = resolve(request(3, "three.example.com", TestDns.A));
        assertEquals(TestDns.SERVFAIL, third.getAnswer().rcode());
        assertEquals(Outcome.FAILED, lastOutcome());
        assertEquals("too many of this client's questions waiting on upstream", lastEvent().detail());
        assertEquals(2, asked_.size());

        // Someone else is asked for, and joining a question already asked counts against no one.
        resolve(request(other, 4, "four.example.com", TestDns.A));
        final Captured joined = resolve(request(5, "four.example.com", TestDns.A));
        assertEquals(3, asked_.size());
        assertNull(joined.getAnswer(), "waits on the question already asked");

        // Each device behind a forwarder trusted with Client Subnet options has a share of its own.
        resolve(new Request(FORWARDER, Request.Transport.UDP, 6, 0, 1, "five.example.com", TestDns.A, 1, true, 0,
                new Request.Edns(512, false, InetAddresses.forString("192.168.77.60")), System.nanoTime()));
        assertEquals(4, asked_.size());

        // Once one of its questions is answered (or fails), the client may ask another.
        asked_.get(0).callback().answered(upstreamAnswer("one.example.com", "192.0.2.1"), UPSTREAM);
        asked_.get(1).callback().failed("no answer");
        resolve(request(7, "six.example.com", TestDns.A));
        resolve(request(8, "seven.example.com", TestDns.A));
        assertEquals(6, asked_.size());
        assertEquals(4, resolver_.counters().pending());
    }

    @Test
    public void refreshesCountAgainstTheClientWhoseQuerySetThemOffTest() throws Exception {
        resolver_ = resolver(true, 8, 1);
        resolve(request(1, "used.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("used.example.com", "192.0.2.2"), UPSTREAM);

        resolve(request(2, "old.example.com", TestDns.A));
        asked_.get(1).callback().answered(upstreamAnswer("old.example.com", "192.0.2.3"), UPSTREAM);
        now_ += 301_000L;

        // Served stale and refreshed behind it: the refresh is the client's one question waiting.
        resolve(request(3, "used.example.com", TestDns.A));
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals(3, asked_.size());
        assertEquals(TestDns.SERVFAIL, resolve(request(4, "new.example.com", TestDns.A)).getAnswer().rcode());
        final Captured old = resolve(request(5, "old.example.com", TestDns.A));
        assertEquals(Outcome.STALE, lastOutcome(), "served stale all the same");
        assertEquals("expired answer: served stale, not refreshed: too many of this client's questions waiting"
                + " on upstream", lastEvent().detail());
        assertNotNull(old.getRelayed());
        assertEquals(3, asked_.size(), "but not refreshed");

        // Someone else's are asked, and once the refresh is answered, so are the client's.
        resolve(request(new InetSocketAddress("192.168.77.51", 5353), 6, "old.example.com", TestDns.A));
        assertEquals(4, asked_.size());
        asked_.get(2).callback().answered(upstreamAnswer("used.example.com", "192.0.2.4"), UPSTREAM);
        resolve(request(7, "new.example.com", TestDns.A));
        assertEquals(5, asked_.size());
    }

    @Test
    public void dropsPrivateAddressesFromUpstreamUnlessAllowedTest() throws Exception {
        final Captured rebind = resolve(request(1, "evil.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("evil.example.com", "10.0.0.5"), UPSTREAM);
        assertEquals(0, rebind.getAnswer().records().size());
        assertNull(rebind.getRelayed());
        assertEquals(Outcome.REBIND, lastOutcome());

        final Captured localhost = resolve(request(2, "local.example.com", TestDns.A));
        asked_.get(1).callback().answered(upstreamAnswer("local.example.com", "127.0.0.1"), UPSTREAM);
        assertTrue(localhost.getRelayed() != null, "rebind-localhost-ok");

        final Captured ok = resolve(request(3, "nas.rebind-ok.foobar", TestDns.A));
        asked_.get(2).callback().answered(upstreamAnswer("nas.rebind-ok.foobar", "192.168.77.5"), UPSTREAM);
        assertTrue(ok.getRelayed() != null, "rebind-domain-ok");
    }

    @Test
    public void cachesWhatUpstreamBlocksAndDropsItAgainOnEveryHitTest() throws Exception {
        // NextDNS blocks a name by answering 0.0.0.0: blocked upstream, and kept, so the next
        // query for it is answered (dropped) here without asking again.
        final Captured first = resolve(request(1, "tracker.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("tracker.example.com", "0.0.0.0"), UPSTREAM);
        assertEquals(Rcodes.NOERROR, first.getAnswer().rcode());
        assertEquals(0, first.getAnswer().records().size());
        assertEquals(Outcome.BLOCKED_UPSTREAM, lastOutcome());

        final Captured second = resolve(request(2, "Tracker.Example.com", TestDns.A));
        assertEquals(1, asked_.size(), "not asked again");
        assertEquals(0, second.getAnswer().records().size());
        assertNull(second.getRelayed(), "never the cached 0.0.0.0 itself");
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
        assertEquals(0, again.getAnswer().records().size());
        assertNull(again.getRelayed());
        assertEquals(Outcome.REBIND, lastOutcome());
        assertEquals(2L, resolver_.counters().blockedFromCache());
    }

    @Test
    public void servesAnExpiredAnswerWhenUpstreamFailsThenAtOnceForAWhileTest() throws Exception {
        resolve(request(1, "stale.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("stale.example.com", "192.0.2.20"), UPSTREAM);
        // Expired (TTL 300 s), and upstream doesn't answer.
        now_ += 301_000L;
        final Captured waited = resolve(request(2, "stale.example.com", TestDns.A));
        assertEquals(2, asked_.size(), "asked again first");
        assertNull(waited.getRelayed());

        asked_.get(1).callback().failed("no answer from upstream in 3000 ms");
        final Message stale = Message.parse(waited.getRelayed());
        assertEquals(2, stale.id());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.20")), stale.addresses());
        assertEquals(ResponseCache.STALE_TTL_SECONDS, stale.minTtl().getAsLong());
        assertEquals(Outcome.STALE, lastOutcome());

        // Moments later: at once, without asking upstream again.
        now_ += 10_000L;
        final Captured atOnce = resolve(request(3, "stale.example.com", TestDns.A));
        assertEquals(3, Message.parse(atOnce.getRelayed()).id());
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals(2, asked_.size());

        // Once the failure is older than the recheck time, upstream is asked again, and its answer wins.
        now_ += ResponseCache.FAILURE_RECHECK_MILLIS;
        final Captured fresh = resolve(request(4, "stale.example.com", TestDns.A));
        assertEquals(3, asked_.size());
        asked_.get(2).callback().answered(upstreamAnswer("stale.example.com", "192.0.2.21"), UPSTREAM);
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.21")),
                Message.parse(fresh.getRelayed()).addresses());
        assertEquals(Outcome.FORWARDED, lastOutcome());
    }

    @Test
    public void servesAnExpiredAnswerForServfailButServfailWithoutOneTest() throws Exception {
        resolve(request(1, "flaky.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("flaky.example.com", "192.0.2.22"), UPSTREAM);
        now_ += 301_000L;
        final Captured kept = resolve(request(2, "flaky.example.com", TestDns.A));
        asked_.get(1).callback().answered(servfail("flaky.example.com"), UPSTREAM);

        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.22")),
                Message.parse(kept.getRelayed()).addresses());
        assertEquals(Outcome.STALE, lastOutcome());

        // Never cached: SERVFAIL is passed on as before.
        final Captured none = resolve(request(3, "never.example.com", TestDns.A));
        asked_.get(2).callback().answered(servfail("never.example.com"), UPSTREAM);
        assertEquals(Rcodes.SERVFAIL, Message.parse(none.getRelayed()).rcode());
        asked_.clear();
        final Captured failed = resolve(request(4, "never.example.com", TestDns.A));

        asked_.get(0).callback().failed("no answer from upstream in 3000 ms");
        assertEquals(Rcodes.SERVFAIL, failed.getAnswer().rcode());
        assertEquals(Outcome.FAILED, lastOutcome());
    }

    @Test
    public void dropsAnExpiredBlockAgainWhenServingItStaleTest() throws Exception {
        resolve(request(1, "tracker.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("tracker.example.com", "0.0.0.0"), UPSTREAM);
        now_ += 301_000L;
        final Captured reply = resolve(request(2, "tracker.example.com", TestDns.A));
        asked_.get(1).callback().failed("no answer from upstream in 3000 ms");

        assertNull(reply.getRelayed());
        assertEquals(Rcodes.NOERROR, reply.getAnswer().rcode());
        assertTrue(reply.getAnswer().records().isEmpty());
        assertEquals(Outcome.BLOCKED_UPSTREAM, lastOutcome());
    }

    @Test
    public void refreshesAnAnswerInUseBeforeItExpiresTest() throws Exception {
        resolve(request(1, "busy.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("busy.example.com", "192.0.2.30"), UPSTREAM);
        now_ += 200_000L;
        resolve(request(2, "busy.example.com", TestDns.A));
        assertEquals(1, asked_.size(), "not yet in the last tenth of its 300 s");

        now_ += 71_000L;
        final Captured hit = resolve(request(3, "busy.example.com", TestDns.A));
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.30")),
                Message.parse(hit.getRelayed()).addresses());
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
                Message.parse(refreshed.getRelayed()).addresses());
        assertEquals(0, resolver_.counters().pending());
    }

    @Test
    public void clientsAskingOnceItExpiresWaitOnTheRefreshTest() throws Exception {
        resolve(request(1, "slowrefresh.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("slowrefresh.example.com", "192.0.2.40"), UPSTREAM);
        now_ += 280_000L;
        resolve(request(2, "slowrefresh.example.com", TestDns.A));
        assertEquals(2, asked_.size());
        now_ += 21_000L;

        final Captured waiting = resolve(request(3, "slowrefresh.example.com", TestDns.A));
        assertEquals(2, asked_.size(), "joins the refresh");
        asked_.get(1).callback().answered(upstreamAnswer("slowrefresh.example.com", "192.0.2.41"), UPSTREAM);
        assertEquals(3, Message.parse(waiting.getRelayed()).id());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.41")),
                Message.parse(waiting.getRelayed()).addresses());
    }

    @Test
    public void keepsServingTheCachedAnswerWhenARefreshFailsThenServesItStaleTest() throws Exception {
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
                Message.parse(afterServfail.getRelayed()).addresses());

        // Once it expires it's asked for again; then a refresh of the new answer times out: it stays too.
        now_ += 20_000L;
        final Captured expired = resolve(request(4, "keep.example.com", TestDns.A));
        assertEquals(3, asked_.size(), "expired: asked again");
        asked_.get(2).callback().answered(upstreamAnswer("keep.example.com", "192.0.2.51"), UPSTREAM);
        assertEquals(Outcome.FORWARDED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.51")),
                Message.parse(expired.getRelayed()).addresses());

        now_ += 271_000L;
        resolve(request(5, "keep.example.com", TestDns.A));
        assertEquals(4, asked_.size(), "refreshed ahead of time");
        asked_.get(3).callback().failed("no answer from upstream in 3000 ms");
        now_ += 10_000L;
        final Captured afterTimeout = resolve(request(6, "keep.example.com", TestDns.A));

        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.51")),
                Message.parse(afterTimeout.getRelayed()).addresses());

        // Expired, with upstream still failing: served stale.
        now_ += 20_000L;
        final Captured stale = resolve(request(7, "keep.example.com", TestDns.A));
        assertEquals(5, asked_.size());
        asked_.get(4).callback().failed("no answer from upstream in 3000 ms");
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.51")),
                Message.parse(stale.getRelayed()).addresses());
    }

    @Test
    public void asksWithEdnsAndCachesOneCopyForClientsWithEdnsAndWithoutTest() throws Exception {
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
                Message.parse(edns.getRelayed()).addresses());
        assertNull(opt(resolve(request(3, "shared.example.com", TestDns.A))));

        // DNSSEC records are another answer, asked for with the DO bit, which the OPT record echoes.
        final Captured dnssec = resolve(ednsRequest(4, "shared.example.com", true));
        assertEquals(2, asked_.size());
        assertTrue(asked_.get(1).edns().dnssecOk());
        asked_.get(1).callback().answered(upstreamAnswer("shared.example.com", "192.0.2.5", true), UPSTREAM);
        assertEquals(0x8000L, opt(dnssec).ttl());
    }

    @Test
    public void servesAnExpiredAnswerAtOnceAndRefreshesItBehindTest() throws Exception {
        resolver_ = resolver(true);
        resolve(request(1, "old.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("old.example.com", "192.0.2.60"), UPSTREAM);
        now_ += 301_000L;

        final Captured expired = resolve(request(2, "old.example.com", TestDns.A));
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals("served stale, refreshing from upstream",
                log_.all().get(log_.all().size() - 1).detail().replace("expired answer: ", ""));
        final Message served = Message.parse(expired.getRelayed());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.60")), served.addresses());
        assertEquals(ResponseCache.STALE_TTL_SECONDS, served.minTtl().getAsLong());
        assertEquals(2, asked_.size(), "asked again behind it");

        // Asked again meanwhile: served stale too, without asking twice.
        resolve(request(3, "old.example.com", TestDns.A));
        assertEquals(Outcome.STALE, lastOutcome());
        assertEquals(2, asked_.size());
        assertEquals(Outcome.STALE, resolver_.preview("old.example.com", TestDns.A).outcome());

        asked_.get(1).callback().answered(upstreamAnswer("old.example.com", "192.0.2.61"), UPSTREAM);
        final Captured fresh = resolve(request(4, "old.example.com", TestDns.A));
        assertEquals(Outcome.CACHED, lastOutcome());
        assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.61")),
                Message.parse(fresh.getRelayed()).addresses());
        assertEquals(1L, resolver_.counters().expiredRefreshed());
        assertEquals(Outcome.CACHED, resolver_.preview("old.example.com", TestDns.A).outcome(), "fresh again");
    }

    @Test
    public void anUncacheableAnswerFromARefreshReplacesTheExpiredOneTest() throws Exception {
        resolver_ = resolver(true);
        resolve(request(1, "gone.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("gone.example.com", "192.0.2.70"), UPSTREAM);
        now_ += 301_000L;
        resolve(request(2, "gone.example.com", TestDns.A));
        assertEquals(Outcome.STALE, lastOutcome());

        // The name is gone now, by an answer that can't be cached (no SOA): the old one isn't kept.
        asked_.get(1).callback().answered(emptyAnswer("gone.example.com", TestDns.NXDOMAIN), UPSTREAM);
        final Captured next = resolve(request(3, "gone.example.com", TestDns.A));
        assertNull(next.getRelayed(), "waits on upstream, not served the old answer stale");
        assertEquals(3, asked_.size());
        asked_.get(2).callback().answered(emptyAnswer("gone.example.com", TestDns.NXDOMAIN), UPSTREAM);
        assertEquals(TestDns.NXDOMAIN, Message.parse(next.getRelayed()).rcode());
        assertEquals(Outcome.FORWARDED, lastOutcome());
        assertEquals(Outcome.FORWARDED, resolver_.preview("gone.example.com", TestDns.A).outcome());
    }

    @Test
    public void keepsServingTheExpiredAnswerWhenItsRefreshFailsTest() throws Exception {
        resolver_ = resolver(true);
        resolve(request(1, "flaky.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("flaky.example.com", "192.0.2.71"), UPSTREAM);
        now_ += 301_000L;

        // Its refreshes get errors, then an answer cut short (over TLS, never asked again over TCP),
        // which say nothing of the name: each leaves the expired answer be.
        int id = 2;
        final List<Message> failures = ImmutableList.of(emptyAnswer("flaky.example.com", Rcodes.REFUSED),
                emptyAnswer("flaky.example.com", Rcodes.FORMERR), emptyAnswer("flaky.example.com", Rcodes.NOTIMP),
                emptyAnswer("flaky.example.com", Rcodes.NOERROR, true));
        for (final Message failure : failures) {
            now_ += ResponseCache.FAILURE_RECHECK_MILLIS + 1L;
            resolve(request(id++, "flaky.example.com", TestDns.A));
            asked_.getLast().callback().answered(failure, UPSTREAM);

            final Captured stale = resolve(request(id++, "flaky.example.com", TestDns.A));
            assertEquals(Outcome.STALE, lastOutcome(), Rcodes.name(failure.rcode()) + " " + failure.isTruncated());
            assertEquals(ImmutableList.of(InetAddresses.forString("192.0.2.71")),
                    Message.parse(stale.getRelayed()).addresses());
        }

        assertEquals(5, asked_.size());
    }

    @Test
    public void asksUpstreamForAnExpiredAnswerWithoutServeExpiredTest() throws Exception {
        resolve(request(1, "old.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("old.example.com", "192.0.2.60"), UPSTREAM);
        now_ += 301_000L;
        final Captured waiting = resolve(request(2, "old.example.com", TestDns.A));
        assertNull(waiting.getRelayed(), "waits on upstream");
        assertEquals(2, asked_.size());
        assertEquals(Outcome.FORWARDED, resolver_.preview("old.example.com", TestDns.A).outcome());
    }

}
