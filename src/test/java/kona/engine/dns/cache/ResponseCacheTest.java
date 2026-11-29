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
import kona.FakeUpstream;
import kona.TestDns;
import kona.engine.dns.Message;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class ResponseCacheTest {

    private static ResponseCache.Key key(
            final String name) {
        return new ResponseCache.Key(name, TestDns.A, 1, false, false, false);
    }

    private static Message answer(
            final String name,
            final int rcode,
            final List<byte[]> answers,
            final List<byte[]> authority) throws Exception {
        final FakeUpstream.Query query = new FakeUpstream.Query(name, TestDns.A, 1, false, false, false,
                TestDns.query(1, name, TestDns.A), new InetSocketAddress("127.0.0.1", 53));
        return Message.parse(FakeUpstream.answer(query, rcode, false, answers, authority));
    }

    @Test
    public void keepsAnswersForTheirTtlCountingDown() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true);
        assertTrue(cache.put(key("a.example.com"), answer("a.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeUpstream.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L));
        assertEquals(60L, cache.get(key("a.example.com"), 500L).minTtl().getAsLong());
        assertEquals(30L, cache.get(key("a.example.com"), 30_000L).minTtl().getAsLong());
        assertNull(cache.get(key("a.example.com"), 60_000L), "expired");
        final ResponseCache.Stats stats = cache.stats();
        assertEquals(2L, stats.hits());
        assertEquals(1L, stats.misses());
        assertEquals(0, stats.size());
    }

    @Test
    public void doesntKeepAnswersOverFourKilobytes() throws Exception {
        final ImmutableList.Builder<byte[]> many = ImmutableList.builder();
        for (int i = 0; i < 80; i++) {
            many.add(FakeUpstream.txt(300, "a long text record to make the answer bigger than 4 KB " + i));
        }
        final Message big = answer("big.example.com", TestDns.NOERROR, many.build(), ImmutableList.of());
        assertTrue(big.length() > ResponseCache.MAX_CACHED_LENGTH, big.length() + " bytes");
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true);
        assertFalse(cache.put(key("big.example.com"), big, 0L));
        assertNull(cache.get(key("big.example.com"), 0L));
        assertEquals(0, cache.stats().size());
    }

    @Test
    public void raisesShortTtlsAndCapsLongOnes() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 300L, 3_600L, true);
        cache.put(key("short.example.com"), answer("short.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeUpstream.ipv4(5, "192.0.2.1")), ImmutableList.of()), 0L);
        cache.put(key("long.example.com"), answer("long.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeUpstream.ipv4(604_800, "192.0.2.2")), ImmutableList.of()), 0L);
        assertEquals(300L, cache.get(key("short.example.com"), 0L).minTtl().getAsLong(), "min-cache-ttl");
        assertEquals(3_600L, cache.get(key("long.example.com"), 0L).minTtl().getAsLong());
        assertFalse(cache.get(key("short.example.com"), 299_000L) == null);
    }

    @Test
    public void cachesNegativeAnswersOnlyIfAskedAndOnlyWithAnSoa() throws Exception {
        final Message nxdomain = answer("missing.example.com", TestDns.NXDOMAIN, ImmutableList.of(),
                ImmutableList.of(FakeUpstream.soa(3600, 60)));
        final ResponseCache negative = new ResponseCache(10, 300L, 86_400L, true);
        assertTrue(negative.put(key("missing.example.com"), nxdomain, 0L));
        assertNull(negative.get(key("missing.example.com"), 60_000L), "for the SOA's 60 s, not min-ttl");
        final ResponseCache noNegative = new ResponseCache(10, 0L, 86_400L, false);
        assertFalse(noNegative.put(key("missing.example.com"), nxdomain, 0L), "dnsmasq's no-negcache");
        assertFalse(negative.put(key("nosoa.example.com"), answer("nosoa.example.com", TestDns.NXDOMAIN,
                ImmutableList.of(), ImmutableList.of()), 0L));
        assertFalse(negative.put(key("fail.example.com"), answer("fail.example.com", TestDns.SERVFAIL,
                ImmutableList.of(), ImmutableList.of(FakeUpstream.soa(3600, 60))), 0L), "never SERVFAIL");
    }

    @Test
    public void dropsTheLeastRecentlyUsedWhenFull() throws Exception {
        final ResponseCache cache = new ResponseCache(2, 0L, 86_400L, true);
        for (final String name : ImmutableList.of("a.example.com", "b.example.com")) {
            cache.put(key(name), answer(name, TestDns.NOERROR, ImmutableList.of(FakeUpstream.ipv4(60, "192.0.2.1")),
                    ImmutableList.of()), 0L);
        }
        cache.get(key("a.example.com"), 0L);
        cache.put(key("c.example.com"), answer("c.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeUpstream.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        assertNull(cache.peek(key("b.example.com"), 0L));
        assertFalse(cache.peek(key("a.example.com"), 0L) == null);
        assertEquals(1L, cache.stats().evicted());
        assertFalse(new ResponseCache(0, 0L, 86_400L, true).put(key("a.example.com"), answer("a.example.com",
                TestDns.NOERROR, ImmutableList.of(FakeUpstream.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L),
                "size 0 caches nothing");
    }

    @Test
    public void restoresWhatItSavedAgedByTheTimeDown() throws Exception {
        final ResponseCache cache = new ResponseCache(10, 0L, 86_400L, true);
        cache.put(key("short.example.com"), answer("short.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeUpstream.ipv4(60, "192.0.2.1")), ImmutableList.of()), 0L);
        cache.put(key("long.example.com"), answer("long.example.com", TestDns.NOERROR,
                ImmutableList.of(FakeUpstream.ipv4(600, "192.0.2.2")), ImmutableList.of()), 0L);
        final List<ResponseCache.Saved> saved = cache.save(10_000L);
        assertEquals(2, saved.size());

        // Back after 2 minutes down, in a new process with a new clock: the 60 s answer has
        // expired; the 600 s one is 130 s older.
        final ResponseCache restored = new ResponseCache(10, 0L, 86_400L, true);
        assertEquals(1, restored.restore(saved, 5_000_000L, 120_000L));
        assertNull(restored.get(key("short.example.com"), 5_000_000L));
        final Message answer = restored.get(key("long.example.com"), 5_000_000L);
        assertEquals(470L, answer.minTtl().getAsLong());
    }

}
