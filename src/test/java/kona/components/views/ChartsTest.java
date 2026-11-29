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

import com.google.common.collect.ImmutableList;
import kona.engine.metrics.RateMeter;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class ChartsTest {

    private static List<Long> minutes(
            final int from,
            final int to,
            final long each) {
        final Long[] minutes = Collections.nCopies(RateMeter.DAY_MINUTES, 0L).toArray(new Long[0]);
        for (int i = from; i < to; i++) {
            minutes[i] = each;
        }
        return ImmutableList.copyOf(minutes);
    }

    @Test
    public void drawsEverySeriesOnOneScale() {
        // 30 answered here in the first quarter hour; 15 by upstream in the last minute.
        final List<Long> here = minutes(0, 15, 2L);
        final List<Long> upstream = minutes(RateMeter.DAY_MINUTES - 1, RateMeter.DAY_MINUTES, 15L);
        final List<Long> blocked = minutes(0, 0, 0L);
        final View.Day day = Charts.day(new RateMeter.Day(RateMeter.MINUTE_MILLIS, here, upstream, blocked,
                minutes(0, RateMeter.DAY_MINUTES, -1L)), Charts.DAY_CHART);
        final String[] herePoints = day.here().split(" ");
        assertEquals(96, herePoints.length);
        assertEquals("0.0,1.0", herePoints[0], "the peak, at the top");
        assertEquals("288.0,71.0", herePoints[95], "nothing, at the bottom");
        final String[] upstreamPoints = day.upstream().split(" ");
        assertEquals("288.0,36.0", upstreamPoints[95], "half the peak, half way up");
        assertEquals("30", day.totalHere());
        assertEquals("15", day.totalUpstream());
        assertEquals("0", day.totalBlocked());
        assertTrue(day.summary().endsWith("busiest minute 15 queries"), day.summary());
        assertEquals("", day.latency(), "nothing forwarded: no latency line");
        assertEquals("", day.typicalLatency());
    }

    @Test
    public void drawsUpstreamLatencyOnItsOwnScaleBrokenWhereNothingWasForwarded() {
        // 20 ms through the first quarter hour, nothing after until 40 ms in the last.
        final List<Long> latency = minutes(0, RateMeter.DAY_MINUTES, -1L).stream()
                .collect(ImmutableList.toImmutableList());
        final Long[] micros = latency.toArray(new Long[0]);
        for (int i = 0; i < 15; i++) {
            micros[i] = 20_000L;
        }
        micros[RateMeter.DAY_MINUTES - 1] = 40_000L;
        final List<Long> none = minutes(0, 0, 0L);
        final View.Day day = Charts.day(new RateMeter.Day(RateMeter.MINUTE_MILLIS, none, none, none,
                ImmutableList.copyOf(micros)), Charts.DAY_CHART);
        // Two subpaths, each a point drawn as a dot: 40 ms (the highest) at 70 / 1.25 = 56 up.
        assertEquals("M0.0,43.0 L0.0,43.0 M288.0,15.0 L288.0,15.0", day.latency());
        assertEquals("20 ms", day.typicalLatency());
        assertTrue(day.summary().endsWith("upstream typically answered in 20 ms"), day.summary());
    }

    @Test
    public void drawsAQuietDayFlat() {
        final List<Long> none = minutes(0, 0, 0L);
        final View.Day day = Charts.day(new RateMeter.Day(RateMeter.MINUTE_MILLIS, none, none, none,
                minutes(0, RateMeter.DAY_MINUTES, -1L)), Charts.DAY_CHART);
        for (final String point : day.blocked().split(" ")) {
            assertTrue(point.endsWith(",71.0"), point);
        }
        assertEquals("Last 24 hours: 0 queries answered here, 0 by upstream, 0 blocked", day.summary());
    }

}
