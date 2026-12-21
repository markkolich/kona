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

package kona.engine.metrics;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class RateMeterTest {

    @Test
    public void countsEachCompleteSecondBySeriesTest() {
        final RateMeter meter = new RateMeter(10_000L);
        meter.add(10_100L, Outcome.HOSTS);
        meter.add(10_200L, Outcome.CACHED);
        meter.add(10_300L, Outcome.FORWARDED);
        meter.add(11_100L, Outcome.BLOCKED);
        meter.add(11_200L, Outcome.BLOCKED_UPSTREAM);
        final RateMeter.Live live = meter.live(12_000L);
        assertEquals(11L, live.second(), "the newest complete second");
        assertEquals(RateMeter.LIVE_SECONDS, live.here().size());
        final int last = RateMeter.LIVE_SECONDS - 1;

        assertEquals(2L, live.here().get(last - 1));
        assertEquals(1L, live.upstream().get(last - 1));
        assertEquals(2L, live.blocked().get(last));
        assertEquals(5L, meter.snapshot(12_000L).lastMinute());
        assertEquals(1.0, meter.snapshot(12_000L).perSecond());
    }

    @Test
    public void keepsEachMinuteOfTheLastDayBySeriesTest() {
        final RateMeter meter = new RateMeter(0L);
        meter.add(1_000L, Outcome.HOSTS);
        meter.add(2_000L, Outcome.FORWARDED);
        meter.add(61_000L, Outcome.BLOCKED_UPSTREAM);
        meter.add(61_500L, Outcome.CACHED);
        final RateMeter.Day day = meter.day(90_000L);
        assertEquals(RateMeter.DAY_MINUTES, day.here().size());
        final int last = RateMeter.DAY_MINUTES - 1;

        assertEquals(1L, day.here().get(last - 1), "the minute before");
        assertEquals(1L, day.upstream().get(last - 1));
        assertEquals(1L, day.here().get(last), "the minute under way");
        assertEquals(1L, day.blocked().get(last));

        // A day on, the first minute has gone and the second is the oldest; a day after that, both.
        final long day1 = RateMeter.DAY_MINUTES * RateMeter.MINUTE_MILLIS;
        final RateMeter.Day later = meter.day(day1 + 1_000L);
        assertEquals(1L, later.here().get(0));
        assertEquals(0L, later.upstream().stream().mapToLong(Long::longValue).sum());
        final RateMeter.Day muchLater = meter.day(3 * day1);
        assertEquals(0L, muchLater.here().stream().mapToLong(Long::longValue).sum());
        assertEquals(0L, muchLater.blocked().stream().mapToLong(Long::longValue).sum());
    }

    @Test
    public void keepsEachMinutesMedianUpstreamRoundTripTest() {
        final RateMeter meter = new RateMeter(0L);
        for (final long micros : new long[] {30_000L, 10_000L, 20_000L}) {
            meter.upstreamLatency(1_000L, micros);
        }

        meter.upstreamLatency(61_000L, 50_000L);
        final List<Long> latency = meter.day(90_000L).upstreamMicros();
        final int last = RateMeter.DAY_MINUTES - 1;
        assertEquals(20_000L, latency.get(last - 1), "the median of a minute that has ended");
        assertEquals(50_000L, latency.get(last), "the minute under way, so far");
        assertEquals(-1L, latency.get(last - 2), "a minute nothing was forwarded");
        // Long after, all of it gone.
        assertTrue(meter.day(3 * RateMeter.DAY_MINUTES * RateMeter.MINUTE_MILLIS).upstreamMicros().stream()
                .allMatch(m -> m == -1L));
    }

    @Test
    public void samplesABusyMinutesRoundTripsWithoutGrowingTest() {
        final RateMeter meter = new RateMeter(0L);
        // Ten times the samples kept, all 5 ms but for a few slow ones: the median stays 5 ms.
        for (int i = 0; i < RateMeter.MAX_SAMPLES_PER_MINUTE * 10; i++) {
            meter.upstreamLatency(1_000L, i % 100 == 0 ? 900_000L : 5_000L);
        }

        assertEquals(5_000L, meter.day(1_000L).upstreamMicros().get(RateMeter.DAY_MINUTES - 1));
    }

    @Test
    public void restoresTheDayMovedOnByTheMinutesDownTest() {
        final RateMeter before = new RateMeter(0L);
        before.add(1_000L, Outcome.FORWARDED);
        before.upstreamLatency(1_000L, 25_000L);
        before.answered(1_000L, false);
        before.add(61_000L, Outcome.HOSTS);
        before.answered(61_000L, true);
        before.answered(62_000L, true);
        final RateMeter.Day saved = before.day(90_000L);

        // A new process, its clock elsewhere, 3 minutes later by the wall clock.
        final RateMeter after = new RateMeter(7_000_000L);
        after.restore(saved, 7_000_000L, 3L);
        final RateMeter.Day day = after.day(7_000_000L);
        final int last = RateMeter.DAY_MINUTES - 1;
        assertEquals(1L, day.upstream().get(last - 4), "the minute before the one under way, 3 more back");
        assertEquals(25_000L, day.upstreamMicros().get(last - 4));
        assertEquals(1L, day.here().get(last - 3));
        assertEquals(0L, day.here().get(last));
        assertEquals(1L, day.fromUpstream().get(last - 4));
        assertEquals(2L, day.fromCache().get(last - 3));
        assertEquals(0L, day.fromCache().get(last));
        assertEquals(1L, day.fromHosts().get(last - 3));
    }

    @Test
    public void restoresWhatAnOlderKonaSavedWithoutTheCacheCountsTest() {
        final RateMeter before = new RateMeter(0L);
        before.add(1_000L, Outcome.FORWARDED);
        before.upstreamLatency(1_000L, 25_000L);
        final RateMeter.Day saved = before.day(90_000L);
        final RateMeter.Day older = new RateMeter.Day(saved.minuteMillis(), saved.here(), saved.upstream(),
                saved.blocked(), saved.upstreamMicros(), List.of(), List.of(), List.of());
        final RateMeter after = new RateMeter(7_000_000L);
        after.restore(older, 7_000_000L, 0L);
        final RateMeter.Day day = after.day(7_000_000L);

        assertEquals(1L, day.upstream().get(RateMeter.DAY_MINUTES - 2), "the rest is still put back");
        assertEquals(25_000L, day.upstreamMicros().get(RateMeter.DAY_MINUTES - 2));
        assertTrue(day.fromCache().stream().allMatch(c -> c == 0L));
        assertTrue(day.fromHosts().stream().allMatch(c -> c == 0L));
    }

    @Test
    public void countsWhatTheCacheAndTheHostsFileAnsweredEachMinuteAndForgetsItTest() {
        final RateMeter meter = new RateMeter(0L);
        meter.answered(1_000L, true);
        meter.answered(2_000L, true);
        meter.answered(3_000L, false);
        meter.add(4_000L, Outcome.HOSTS);
        meter.add(5_000L, Outcome.BLOCKED);
        meter.add(6_000L, Outcome.LOCAL);
        meter.answered(61_000L, false);
        final RateMeter.Day day = meter.day(61_000L);
        final int last = RateMeter.DAY_MINUTES - 1;
        assertEquals(2L, day.fromCache().get(last - 1));
        assertEquals(1L, day.fromUpstream().get(last - 1));
        assertEquals(1L, day.fromUpstream().get(last));
        assertEquals(1L, day.fromHosts().get(last - 1), "only what the hosts file answered, not blocked");
        assertEquals(RateMeter.DAY_MINUTES, day.fromCache().size());
        final RateMeter.Day dayLater = meter.day(61_000L + RateMeter.DAY_MINUTES * RateMeter.MINUTE_MILLIS);

        assertTrue(dayLater.fromCache().stream().allMatch(c -> c == 0L), "a day later, gone");
        assertTrue(dayLater.fromHosts().stream().allMatch(c -> c == 0L));
    }

    @Test
    public void forgetsSecondsThatHavePassedTest() {
        final RateMeter meter = new RateMeter(0L);
        meter.add(100L, Outcome.FORWARDED);
        assertEquals(1L, meter.snapshot(1_000L).lastMinute());
        assertEquals(0L, meter.snapshot(62_000L).lastMinute());
        meter.add(500_000L, Outcome.FORWARDED);
        assertEquals(1L, meter.snapshot(501_000L).lastMinute(), "after a long quiet");
    }

}
