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

import com.google.common.collect.ImmutableList;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class UpstreamMeterTest {

    private static final List<InetSocketAddress> SERVERS = ImmutableList.of(
            new InetSocketAddress("192.0.2.53", 853), new InetSocketAddress("2001:db8::53", 853));

    @Test
    public void timesAndCountsEachServerEachMinuteTest() {
        final UpstreamMeter meter = new UpstreamMeter(SERVERS, 0L);
        meter.answered(0, 1_000L, 20_000L);
        meter.answered(0, 2_000L, 30_000L);
        meter.answered(0, 3_000L, 40_000L);
        meter.failed(1, 4_000L);
        meter.answered(1, 61_000L, 90_000L);
        final List<UpstreamMeter.Day> days = meter.day(61_000L);
        final int last = RateMeter.DAY_MINUTES - 1;
        final UpstreamMeter.Day first = days.get(0);
        assertEquals("192.0.2.53:853", first.server());
        assertEquals(30_000L, first.micros().get(last - 1), "the minute's median");
        assertEquals(3L, first.answered().get(last - 1));
        assertEquals(-1L, first.micros().get(last), "nothing answered this minute");
        final UpstreamMeter.Day second = days.get(1);

        assertEquals("[2001:db8::53]:853", second.server());
        assertEquals(1L, second.failed().get(last - 1));
        assertEquals(-1L, second.micros().get(last - 1), "a failure isn't a response time");
        assertEquals(90_000L, second.micros().get(last), "the minute under way, so far");
        assertEquals(RateMeter.DAY_MINUTES, second.answered().size());
    }

    @Test
    public void forgetsWhatsOlderThanADayTest() {
        final UpstreamMeter meter = new UpstreamMeter(SERVERS, 0L);
        meter.answered(0, 1_000L, 20_000L);
        meter.failed(0, 1_000L);
        final UpstreamMeter.Day day = meter.day(1_000L + RateMeter.DAY_MINUTES * RateMeter.MINUTE_MILLIS).get(0);
        assertTrue(day.answered().stream().allMatch(c -> c == 0L));
        assertTrue(day.failed().stream().allMatch(c -> c == 0L));
        assertTrue(day.micros().stream().allMatch(m -> m == -1L));
    }

    @Test
    public void restoresEachServerByNameMovedOnByTheMinutesDownTest() {
        final UpstreamMeter before = new UpstreamMeter(SERVERS, 0L);
        before.answered(1, 1_000L, 25_000L);
        before.failed(1, 1_000L);
        final List<UpstreamMeter.Day> saved = before.day(90_000L);

        // Restarted 2 minutes later by the wall clock, with only the second server, now listed first.
        final UpstreamMeter after = new UpstreamMeter(ImmutableList.of(SERVERS.get(1)), 5_000_000L);
        after.restore(saved, 5_000_000L, 2L);
        final UpstreamMeter.Day day = after.day(5_000_000L).get(0);
        final int last = RateMeter.DAY_MINUTES - 1;
        assertEquals(25_000L, day.micros().get(last - 3), "the minute before the one under way, 2 more back");
        assertEquals(1L, day.answered().get(last - 3));
        assertEquals(1L, day.failed().get(last - 3));
        assertEquals(1, after.day(5_000_000L).size(), "a server no longer asked is left out");
    }

}
