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

package kona.engine.dns.cache;

import com.google.common.collect.ImmutableList;
import kona.FakeAnswers;
import kona.FakeUpstream;
import kona.TestDns;
import kona.engine.dns.Message;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class ResponseCacheTest {

    @Test
    public void keepsAnswersWithoutTheirOptRecordTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        final FakeUpstream.Query query = new FakeUpstream.Query("a.example.com", TestDns.A, 1, false, true, false,
                TestDns.query(1, "a.example.com", TestDns.A), new InetSocketAddress("127.0.0.1", 53));
        final Message withOpt = Message.parse(FakeAnswers.answer(query, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()));
        assertTrue(cache.put(key("a.example.com"), withOpt, 0L));
        final Message cached = cache.get(key("a.example.com"), 0L);
        assertFalse(cached.hasOpt());
        assertEquals(withOpt.length() - 11, cached.length());

        // Saved with one (before answers were kept without), restored without.
        final ResponseCache restored = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        assertEquals(1, restored.restore(ImmutableList.of(
                new ResponseCache.Saved(key("a.example.com"), withOpt.toBytes(), 0L, 60_000L),
                new ResponseCache.Saved(key("a.example.com"), withOpt.toBytes(), 0L, 60_000L)), 0L, 0L),
                "two saved under keys that are now one");
        assertFalse(restored.get(key("a.example.com"), 0L).hasOpt());
    }

    @Test
    public void servesAnExpiredAnswerAtOnceOnlyWithServeExpiredTest() throws Exception {
        final Message a = answer("a.example.com", TestDns.NOERROR, ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")),
                ImmutableList.of());
        final ResponseCache serveExpired = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, true, false);
        final ResponseCache onlyOnFailure = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, false,
                false);
        for (final ResponseCache cache : ImmutableList.of(serveExpired, onlyOnFailure)) {
            cache.put(key("a.example.com"), a, 0L);
            assertNull(cache.expired(key("a.example.com"), 30_000L), "not expired yet");
            assertNull(cache.get(key("a.example.com"), 61_000L));
        }

        assertEquals(ResponseCache.STALE_TTL_SECONDS,
                serveExpired.expired(key("a.example.com"), 61_000L).minTtl().getAsLong());
        assertNull(onlyOnFailure.expired(key("a.example.com"), 61_000L));
        assertNull(serveExpired.expired(key("a.example.com"), 661_000L), "kept no longer than stale");
    }

    @Test
    public void keepsAnswersForTheirTtlCountingDownTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        assertTrue(cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L));
        assertEquals(60L, cache.get(key("a.example.com"), 500L).minTtl().getAsLong());
        assertEquals(30L, cache.get(key("a.example.com"), 30_000L).minTtl().getAsLong());
        assertNull(cache.get(key("a.example.com"), 60_000L), "expired");
        final ResponseCache.Stats stats = cache.stats(0L);
        assertEquals(2L, stats.hits());
        assertEquals(1L, stats.misses());
        assertEquals(0, stats.size());
    }

    @Test
    public void doesntKeepAnswersOverFourKilobytesTest() throws Exception {
        final ImmutableList.Builder<byte[]> many = ImmutableList.builder();
        for (int i = 0; i < 80; i++) {
            many.add(FakeAnswers.txt(300, "a long text record to make the answer bigger than 4 KB " + i));
        }

        final Message big = answer("big.example.com", TestDns.NOERROR, many.build(), ImmutableList.of());
        assertTrue(big.length() > ResponseCache.MAX_CACHED_LENGTH, big.length() + " bytes");
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        assertFalse(cache.put(key("big.example.com"), big, 0L));
        assertNull(cache.get(key("big.example.com"), 0L));
        assertEquals(0, cache.stats(0L).size());
    }

    @Test
    public void raisesShortTtlsAndCapsLongOnesTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 300L, 3_600L, true, 0L, 0L, 0L, 0L, false, false);
        cache.put(key("short.example.com"), answer("short.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(5, "192.0.2.1")), ImmutableList.of()), 0L);
        cache.put(key("long.example.com"), answer("long.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(604_800, "192.0.2.2")), ImmutableList.of()), 0L);
        assertEquals(300L, cache.get(key("short.example.com"), 0L).minTtl().getAsLong(), "min-cache-ttl");
        assertEquals(3_600L, cache.get(key("long.example.com"), 0L).minTtl().getAsLong());
        assertFalse(cache.get(key("short.example.com"), 299_000L) == null);
    }

    @Test
    public void cachesNegativeAnswersOnlyIfAskedAndOnlyWithAnSoaTest() throws Exception {
        final Message nxdomain = answer("missing.example.com", TestDns.NXDOMAIN, ImmutableList.of(),
                ImmutableList.of(FakeAnswers.soa(3600, 60)));
        final ResponseCache negative = new ResponseCache(10, 300L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        assertTrue(negative.put(key("missing.example.com"), nxdomain, 0L));
        assertNull(negative.get(key("missing.example.com"), 60_000L), "for the SOA's 60 s, not min-ttl");
        final ResponseCache noNegative = new ResponseCache(10, 0L, 86_400L, false, 0L, 0L, 0L, 0L, false, false);
        assertFalse(noNegative.put(key("missing.example.com"), nxdomain, 0L), "dnsmasq's no-negcache");
        assertFalse(negative.put(key("nosoa.example.com"), answer("nosoa.example.com", TestDns.NXDOMAIN,
                ImmutableList.of(), ImmutableList.of()), 0L));
        assertFalse(negative.put(key("fail.example.com"), answer("fail.example.com", TestDns.SERVFAIL,
                ImmutableList.of(), ImmutableList.of(FakeAnswers.soa(3600, 60))), 0L), "never SERVFAIL");
    }

    @Test
    public void keepsNoRecordsAndNotFoundAnswersAtLeastTheirOwnMinimumsTest() throws Exception {
        // The SOA allows a minute: min(its TTL, its minimum).
        final Message noRecords = answer("foobar.example.com", TestDns.NOERROR, ImmutableList.of(),
                ImmutableList.of(FakeAnswers.soa(3600, 60)));
        final Message notFound = answer("missing.example.com", TestDns.NXDOMAIN, ImmutableList.of(),
                ImmutableList.of(FakeAnswers.soa(3600, 60)));
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 3_600L, 0L, 0L, 0L, false, false);
        assertTrue(cache.put(key("foobar.example.com"), noRecords, 0L));
        assertTrue(cache.put(key("missing.example.com"), notFound, 0L));

        assertEquals(3_600L, cache.get(key("foobar.example.com"), 0L).minTtl().getAsLong(), "raised to an hour");
        assertEquals(1_800L, cache.get(key("foobar.example.com"), 1_800_000L).minTtl().getAsLong(), "counted down");
        assertFalse(cache.get(key("foobar.example.com"), 3_599_000L) == null);
        assertNull(cache.get(key("foobar.example.com"), 3_600_000L));
        assertNull(cache.get(key("missing.example.com"), 60_000L), "no such name: the SOA's minute");

        // Not found has its own minimum, which leaves no records alone.
        final ResponseCache notFoundToo = new ResponseCache(10, 0L, 86_400L, true, 0L, 900L, 0L, 0L, false, false);
        assertTrue(notFoundToo.put(key("foobar.example.com"), noRecords, 0L));
        assertTrue(notFoundToo.put(key("missing.example.com"), notFound, 0L));
        assertEquals(900L, notFoundToo.get(key("missing.example.com"), 0L).minTtl().getAsLong());
        assertFalse(notFoundToo.get(key("missing.example.com"), 899_000L) == null);
        assertNull(notFoundToo.get(key("missing.example.com"), 900_000L));
        assertNull(notFoundToo.get(key("foobar.example.com"), 60_000L), "no records: the SOA's minute");

        // Never past max-ttl.
        final ResponseCache capped = new ResponseCache(10, 0L, 600L, true, 3_600L, 0L, 0L, 0L, false, false);
        assertTrue(capped.put(key("foobar.example.com"), noRecords, 0L));
        assertNull(capped.get(key("foobar.example.com"), 600_000L));
        // And 0 keeps it for as long as the SOA says.
        final ResponseCache asSaid = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        assertTrue(asSaid.put(key("foobar.example.com"), noRecords, 0L));
        assertNull(asSaid.get(key("foobar.example.com"), 60_000L));
    }

    @Test
    public void keepsNoRecordsWithoutAnSoaOnlyWhenToldHowLongTest() throws Exception {
        // How NextDNS answers a blocked name's HTTPS or AAAA question: no records, and no SOA to say
        // for how long.
        final Message noSoa = answer("blocked.example.com", TestDns.HTTPS, TestDns.NOERROR, ImmutableList.of(),
                ImmutableList.of());
        final ResponseCache.Key https = key("blocked.example.com", TestDns.HTTPS);
        final ResponseCache asDnsmasq = new ResponseCache(10, 0L, 86_400L, true, 3_600L, 0L, 0L, 0L, false, false);
        assertFalse(asDnsmasq.put(https, noSoa, 0L), "not kept, even with no-records-min-ttl");

        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 21_600L, 0L, false, false);
        assertTrue(cache.put(https, noSoa, 0L));
        assertNotNull(cache.get(https, 21_599_000L));
        assertNull(cache.get(https, 21_600_000L), "6 hours");
        // AAAA too, but no other type: an empty A answer without an SOA isn't kept.
        assertTrue(cache.put(key("blocked.example.com", TestDns.AAAA), answer("blocked.example.com", TestDns.AAAA,
                TestDns.NOERROR, ImmutableList.of(), ImmutableList.of()), 0L));
        assertFalse(cache.put(key("blocked.example.com"), answer("blocked.example.com", TestDns.NOERROR,
                ImmutableList.of(), ImmutableList.of()), 0L), "not an A");
        // Only no records: a "not found" answer without an SOA still isn't kept.
        assertFalse(cache.put(key("nosoa.example.com"), answer("nosoa.example.com", TestDns.NXDOMAIN,
                ImmutableList.of(), ImmutableList.of()), 0L));
        // An SOA, where there is one, still says how long.
        assertTrue(cache.put(key("foobar.example.com"), answer("foobar.example.com", TestDns.NOERROR,
                ImmutableList.of(), ImmutableList.of(FakeAnswers.soa(3600, 60))), 0L));
        assertNull(cache.get(key("foobar.example.com"), 60_000L), "the SOA's minute");

        // no-records-min-ttl still applies on top, max-ttl caps it, and nothing negative is kept
        // without kona.cache.negative.
        final ResponseCache raised = new ResponseCache(10, 0L, 86_400L, true, 43_200L, 0L, 21_600L, 0L, false, false);
        assertTrue(raised.put(https, noSoa, 0L));
        assertNotNull(raised.get(https, 43_199_000L));
        final ResponseCache capped = new ResponseCache(10, 0L, 600L, true, 0L, 0L, 21_600L, 0L, false, false);
        assertTrue(capped.put(https, noSoa, 0L));
        assertNull(capped.get(https, 600_000L));
        final ResponseCache noNegative = new ResponseCache(10, 0L, 86_400L, false, 0L, 0L, 21_600L, 0L, false, false);

        assertFalse(noNegative.put(https, noSoa, 0L));
    }

    @Test
    public void dropsTheLeastRecentlyUsedWhenFullTest() throws Exception {
        final ResponseCache cache = new ResponseCache(2, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        for (final String name : ImmutableList.of("a.example.com", "b.example.com")) {
            cache.put(key(name), answer(name, TestDns.NOERROR, ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")),
                    ImmutableList.of()), 0L);
        }

        cache.get(key("a.example.com"), 0L);
        cache.put(key("c.example.com"), answer("c.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        assertNull(cache.peek(key("b.example.com"), 0L));
        assertFalse(cache.peek(key("a.example.com"), 0L) == null);
        assertEquals(1L, cache.stats(0L).evicted());
        final ResponseCache none = new ResponseCache(0, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        assertFalse(none.put(key("a.example.com"), answer("a.example.com",
                TestDns.NOERROR, ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L),
                "size 0 caches nothing");
    }

    @Test
    public void listsWhatItHoldsWithoutUsingAnythingTest() throws Exception {
        final ResponseCache cache = new ResponseCache(2, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, false, true);
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        cache.put(key("b.example.com"), answer("b.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(600, "192.0.2.2")), ImmutableList.of()), 1_000L);
        assertTrue(cache.takePrefetch(key("b.example.com"), 550_000L));

        // The answer for a expired at 60 s, kept to be served stale; b was refreshed ahead of its expiry.
        final List<ResponseCache.Listed> listed = cache.list(120_000L);
        assertEquals(ImmutableList.of("a.example.com", "b.example.com"), names(listed), "least recently used first");
        assertEquals(0L, listed.get(0).storedMillis());
        assertEquals(60_000L, listed.get(0).expiresMillis());
        assertFalse(listed.get(0).prefetched());
        assertEquals(1_000L, listed.get(1).storedMillis());
        assertEquals(601_000L, listed.get(1).expiresMillis());
        assertTrue(listed.get(1).prefetched());
        assertEquals("192.0.2.2", listed.get(1).message().addresses().get(0).getHostAddress());

        // Listing marked nothing used: a is still the one dropped to make room.
        cache.put(key("c.example.com"), answer("c.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.3")), ImmutableList.of()), 120_000L);
        assertEquals(ImmutableList.of("b.example.com", "c.example.com"), names(cache.list(120_000L)));
        assertEquals(0L, cache.stats(120_000L).hits() + cache.stats(120_000L).misses(), "no hit or miss");
        // The answer for c expired at 180 s and is kept to 780 s, b to 1,201 s: past that, though not
        // yet removed, an answer isn't listed.
        assertEquals(ImmutableList.of("b.example.com", "c.example.com"), names(cache.list(700_000L)));
        assertEquals(ImmutableList.of("b.example.com"), names(cache.list(800_000L)));
    }

    @Test
    public void forgetsEveryCopyOfANamesTypeTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        final Message a = answer("a.example.com", TestDns.NOERROR, ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")),
                ImmutableList.of());
        final ResponseCache.Key dnssec = new ResponseCache.Key("a.example.com", TestDns.A, 1, true, false);
        final ResponseCache.Key aaaa = new ResponseCache.Key("a.example.com", TestDns.AAAA, 1, false, false);
        cache.put(key("a.example.com"), a, 0L);
        cache.put(dnssec, a, 0L);
        cache.put(aaaa, a, 0L);
        cache.put(key("b.example.com"), a, 0L);
        assertEquals(ImmutableList.of(key("a.example.com"), dnssec), cache.remove("a.example.com", TestDns.A));
        assertNull(cache.peek(key("a.example.com"), 0L));
        assertNull(cache.peek(dnssec, 0L));
        assertFalse(cache.peek(aaaa, 0L) == null, "another type");
        assertFalse(cache.peek(key("b.example.com"), 0L) == null, "another name");
        assertEquals(ImmutableList.of(), cache.remove("c.example.com", TestDns.A));
    }

    @Test
    public void restoresWhatItSavedAgedByTheTimeDownTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        cache.put(key("short.example.com"), answer("short.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        cache.put(key("long.example.com"), answer("long.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(600, "192.0.2.2")), ImmutableList.of()), 0L);
        final List<ResponseCache.Saved> saved = cache.save(10_000L);
        assertEquals(2, saved.size());

        // Back after 2 minutes down, in a new process with a new clock: the 60 s answer has
        // expired; the 600 s one is 130 s older.
        final ResponseCache restored = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        assertEquals(1, restored.restore(saved, 5_000_000L, 120_000L));
        assertNull(restored.get(key("short.example.com"), 5_000_000L));
        final Message answer = restored.get(key("long.example.com"), 5_000_000L);
        assertEquals(470L, answer.minTtl().getAsLong());
    }

    @Test
    public void keepsExpiredAnswersToServeStaleForAsLongAsSetTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, false, false);
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        assertNull(cache.stale(key("a.example.com"), 59_000L), "not expired: nothing stale");
        assertNull(cache.get(key("a.example.com"), 60_000L), "expired: a miss, so upstream is asked");
        final Message stale = cache.stale(key("a.example.com"), 120_000L);
        assertEquals(ResponseCache.STALE_TTL_SECONDS, stale.minTtl().getAsLong());
        assertEquals("192.0.2.1", stale.addresses().get(0).getHostAddress());
        assertTrue(cache.hasStale(key("a.example.com"), 120_000L));
        assertEquals(1, cache.stats(120_000L).expired());
        assertEquals(0, cache.stats(660_000L).expired(), "past keeping, though not yet removed");
        // Ten minutes past its expiry it's gone.
        assertNull(cache.stale(key("a.example.com"), 660_000L));
        assertEquals(0, cache.stats(660_000L).size());
    }

    @Test
    public void keepsNothingExpiredWithStaleOffTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        assertNull(cache.stale(key("a.example.com"), 60_000L));
        assertFalse(cache.hasStale(key("a.example.com"), 60_000L));
    }

    @Test
    public void servesStaleAtOnceOnlyForAWhileAfterAFailureTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, false, false);
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        assertNull(cache.staleAfterFailure(key("a.example.com"), 70_000L), "nothing has failed yet");
        cache.failed(key("a.example.com"), 70_000L);
        assertEquals(ResponseCache.STALE_TTL_SECONDS,
                cache.staleAfterFailure(key("a.example.com"), 99_000L).minTtl().getAsLong());
        assertNull(cache.staleAfterFailure(key("a.example.com"), 70_000L + ResponseCache.FAILURE_RECHECK_MILLIS),
                "time to ask upstream again");

        // A fresh answer starts over.
        cache.failed(key("a.example.com"), 120_000L);
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.2")), ImmutableList.of()), 125_000L);
        assertNull(cache.staleAfterFailure(key("a.example.com"), 126_000L));
    }

    @Test
    public void prefetchesOnceInTheLastTenthOfAnAnswersLifeTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, true);
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(100, "192.0.2.1")), ImmutableList.of()), 0L);
        assertFalse(cache.takePrefetch(key("a.example.com"), 89_000L));
        assertTrue(cache.takePrefetch(key("a.example.com"), 90_000L));
        assertFalse(cache.takePrefetch(key("a.example.com"), 95_000L), "once");
        assertFalse(cache.takePrefetch(key("a.example.com"), 100_000L), "expired");
        assertFalse(cache.takePrefetch(key("b.example.com"), 0L), "not cached");
        // The refreshed answer can be prefetched in its turn.
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(100, "192.0.2.1")), ImmutableList.of()), 96_000L);
        assertTrue(cache.takePrefetch(key("a.example.com"), 186_000L));

        final ResponseCache off = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 0L, false, false);
        off.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(100, "192.0.2.1")), ImmutableList.of()), 0L);
        assertFalse(off.takePrefetch(key("a.example.com"), 95_000L));
    }

    @Test
    public void savesAndRestoresAnswersKeptToServeStaleTest() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, false, false);
        cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeAnswers.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        final List<ResponseCache.Saved> saved = cache.save(120_000L);
        assertEquals(1, saved.size());
        assertEquals(-60_000L, saved.get(0).remainingMillis());

        final ResponseCache restored = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, false, false);
        assertEquals(1, restored.restore(saved, 1_000_000L, 60_000L));
        assertNull(restored.get(key("a.example.com"), 1_000_000L));
        assertEquals("192.0.2.1", restored.stale(key("a.example.com"), 1_000_000L).addresses().get(0)
                .getHostAddress());
        // Down for longer than it was still kept: gone.
        final ResponseCache downTooLong = new ResponseCache(10, 0L, 86_400L, true, 0L, 0L, 0L, 600_000L, false, false);
        assertEquals(0, downTooLong.restore(saved, 1_000_000L, 540_000L));
    }

    private static ResponseCache.Key key(
            final String name) {
        return key(name, TestDns.A);
    }

    private static ResponseCache.Key key(
            final String name,
            final int type) {
        return new ResponseCache.Key(name, type, 1, false, false);
    }

    private static Message answer(
            final String name,
            final int rcode,
            final List<byte[]> answers,
            final List<byte[]> authority) throws Exception {
        return answer(name, TestDns.A, rcode, answers, authority);
    }

    private static Message answer(
            final String name,
            final int type,
            final int rcode,
            final List<byte[]> answers,
            final List<byte[]> authority) throws Exception {
        final FakeUpstream.Query query = new FakeUpstream.Query(name, type, 1, false, false, false,
                TestDns.query(1, name, type), new InetSocketAddress("127.0.0.1", 53));
        return Message.parse(FakeAnswers.answer(query, rcode, false, answers, authority));
    }

    private static List<String> names(
            final List<ResponseCache.Listed> listed) {
        return listed.stream()
                .map(l -> l.key().name())
                .collect(ImmutableList.toImmutableList());
    }

}
