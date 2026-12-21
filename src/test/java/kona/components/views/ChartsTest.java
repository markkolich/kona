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

import com.google.common.collect.ImmutableList;
import kona.engine.metrics.RateMeter;
import kona.engine.metrics.UpstreamMeter;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class ChartsTest {

    @Test
    public void drawsEverySeriesOnOneScaleTest() {
        // 30 answered here in the first quarter hour; 15 by upstream in the last minute.
        final List<Long> here = minutes(0, 15, 2L);
        final List<Long> upstream = minutes(RateMeter.DAY_MINUTES - 1, RateMeter.DAY_MINUTES, 15L);
        final List<Long> blocked = minutes(0, 0, 0L);
        final Day day = Charts.day(new RateMeter.Day(RateMeter.MINUTE_MILLIS, here, upstream, blocked,
                minutes(0, RateMeter.DAY_MINUTES, -1L), minutes(0, 0, 0L), minutes(0, 0, 0L),
                minutes(0, 0, 0L)), Charts.DAY_CHART);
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
    public void drawsUpstreamLatencyOnItsOwnScaleBrokenWhereNothingWasForwardedTest() {
        // 20 ms through the first quarter hour, nothing after until 40 ms in the last.
        final List<Long> latency = minutes(0, RateMeter.DAY_MINUTES, -1L).stream()
                .collect(ImmutableList.toImmutableList());
        final Long[] micros = latency.toArray(new Long[0]);
        for (int i = 0; i < 15; i++) {
            micros[i] = 20_000L;
        }

        micros[RateMeter.DAY_MINUTES - 1] = 40_000L;
        final List<Long> none = minutes(0, 0, 0L);
        final Day day = Charts.day(new RateMeter.Day(RateMeter.MINUTE_MILLIS, none, none, none,
                ImmutableList.copyOf(micros), minutes(0, 0, 0L), minutes(0, 0, 0L),
                minutes(0, 0, 0L)), Charts.DAY_CHART);
        // Two subpaths, each a point drawn as a dot: 40 ms (the highest) at 70 / 1.25 = 56 up.
        assertEquals("M0.0,43.0 L0.0,43.0 M288.0,15.0 L288.0,15.0", day.latency());
        assertEquals("20 ms", day.typicalLatency());
        assertTrue(day.summary().endsWith("upstream typically answered in 20 ms"), day.summary());
    }

    @Test
    public void drawsAQuietDayFlatTest() {
        final List<Long> none = minutes(0, 0, 0L);
        final Day day = Charts.day(new RateMeter.Day(RateMeter.MINUTE_MILLIS, none, none, none,
                minutes(0, RateMeter.DAY_MINUTES, -1L), minutes(0, 0, 0L), minutes(0, 0, 0L),
                minutes(0, 0, 0L)), Charts.DAY_CHART);
        for (final String point : day.blocked().split(" ")) {
            assertTrue(point.endsWith(",71.0"), point);
        }

        assertEquals("Last 24 hours: 0 queries answered here, 0 by upstream, 0 blocked", day.summary());
    }

    @Test
    public void drawsTheShareAnsweredFromTheCacheTest() {
        // The first quarter hour, 3 of 4 from the cache; the last hour, all 10 from the cache.
        final List<Long> firstQuarter = minutes(0, 15, 3L).subList(0, 15);
        final List<Long> quiet = minutes(0, 0, 0L).subList(15, RateMeter.DAY_MINUTES - 60);
        final List<Long> lastHour = minutes(0, 60, 10L).subList(0, 60);
        final List<Long> cached = ImmutableList.<Long>builder()
                .addAll(firstQuarter)
                .addAll(quiet)
                .addAll(lastHour)
                .build();
        final List<Long> upstream = minutes(0, 15, 1L);
        final CacheDay cache = Charts.cacheDay(new RateMeter.Day(RateMeter.MINUTE_MILLIS, minutes(0, 0, 0L),
                minutes(0, 0, 0L), minutes(0, 0, 0L), minutes(0, 0, -1L), cached, upstream, minutes(0, 0, 0L)),
                Charts.DAY_CHART);
        assertEquals("98%", cache.day(), "645 of 660");
        assertEquals("100%", cache.lastHour());
        // 75% three quarters of the way up the 70 between 1 and 71; broken through the quiet hours,
        // then 100% at the top for the last hour's four points.
        assertTrue(cache.line().startsWith("M0.0,18.5 L0.0,18.5 M"), cache.line());
        assertTrue(cache.line().endsWith("L288.0,1.0"), cache.line());
        assertEquals(2, cache.line().split("M").length - 1, "two subpaths");
        assertTrue(cache.summary().contains("of 660 queries answered, 98% from the cache and 0% from the hosts file"),
                cache.summary());
        assertTrue(cache.hostsLine().startsWith("M0.0,71.0 L0.0,71.0 M"), "the hosts file's 0%, along the foot");
        assertTrue(cache.hostsLine().endsWith("L288.0,71.0"), cache.hostsLine());
    }

    @Test
    public void drawsTheHostsFilesShareBesideTheCachesTest() {
        // The first quarter hour, 2 a minute from the cache, 1 from the hosts file and 1 by upstream;
        // the last hour, 3 a minute from the hosts file and 1 by upstream.
        final List<Long> firstQuarter = minutes(0, 15, 1L).subList(0, 15);
        final List<Long> quiet = minutes(0, 0, 0L).subList(15, RateMeter.DAY_MINUTES - 60);
        final List<Long> hostsLastHour = minutes(0, 60, 3L).subList(0, 60);
        final List<Long> upstreamLastHour = minutes(0, 60, 1L).subList(0, 60);
        final List<Long> hosts = ImmutableList.<Long>builder()
                .addAll(firstQuarter)
                .addAll(quiet)
                .addAll(hostsLastHour)
                .build();
        final List<Long> upstream = ImmutableList.<Long>builder()
                .addAll(firstQuarter)
                .addAll(quiet)
                .addAll(upstreamLastHour)
                .build();
        final CacheDay cache = Charts.cacheDay(new RateMeter.Day(RateMeter.MINUTE_MILLIS, minutes(0, 0, 0L),
                minutes(0, 0, 0L), minutes(0, 0, 0L), minutes(0, 0, -1L), minutes(0, 15, 2L), upstream, hosts),
                Charts.DAY_CHART);
        // 30 from the cache, 195 from the hosts file and 75 by upstream: 300.
        assertEquals("10%", cache.day());
        assertEquals("65%", cache.hostsDay());
        assertEquals("0%", cache.lastHour());
        assertEquals("75%", cache.hostsLastHour());
        // Each a share of all three: the cache 50% then 0%, the hosts file 25% then 75%.
        assertTrue(cache.line().startsWith("M0.0,36.0 L0.0,36.0 M"), cache.line());
        assertTrue(cache.line().endsWith("L288.0,71.0"), cache.line());
        assertTrue(cache.hostsLine().startsWith("M0.0,53.5 L0.0,53.5 M"), cache.hostsLine());
        assertTrue(cache.hostsLine().endsWith("L288.0,18.5"), cache.hostsLine());
        assertTrue(cache.summary().endsWith("in the last hour, 0% and 75%"), cache.summary());
    }

    @Test
    public void drawsNoShareBeforeAnythingWasAnsweredTest() {
        final CacheDay cache = Charts.cacheDay(new RateMeter.Day(RateMeter.MINUTE_MILLIS, minutes(0, 0, 0L),
                minutes(0, 0, 0L), minutes(0, 0, 0L), minutes(0, 0, -1L), minutes(0, 0, 0L), minutes(0, 0, 0L),
                minutes(0, 0, 0L)), Charts.DAY_CHART);
        assertEquals("–", cache.day());
        assertEquals("–", cache.lastHour());
        assertEquals("–", cache.hostsDay());
        assertEquals("", cache.line());
        assertEquals("", cache.hostsLine());
    }

    @Test
    public void drawsEachUpstreamServerOnOneScaleWithItsFailuresTest() {
        // One server 20 ms all day and never failing; the other 40 ms in the last quarter hour only,
        // failing a question in its first quarter hour.
        final UpstreamMeter.Day fast = new UpstreamMeter.Day("192.0.2.53:853", minutes(0, RateMeter.DAY_MINUTES,
                20_000L), minutes(0, RateMeter.DAY_MINUTES, 1L), minutes(0, 0, 0L));
        final List<Long> slowMicros = minutes(0, RateMeter.DAY_MINUTES - 15, -1L).stream()
                .map(m -> m == 0L ? 40_000L : m)
                .collect(ImmutableList.toImmutableList());
        final UpstreamMeter.Day slow = new UpstreamMeter.Day("192.0.2.54:853", slowMicros,
                minutes(RateMeter.DAY_MINUTES - 15, RateMeter.DAY_MINUTES, 1L), minutes(0, 1, 2L));
        final UpstreamsDay upstreams = Charts.upstreamsDay(ImmutableList.of(fast, slow),
                ImmutableList.of("192.0.2.53", "192.0.2.54"), Charts.DAY_CHART);
        assertEquals("50 ms", upstreams.scale(), "the highest, 40 ms, with room above it");
        final UpstreamDay first = upstreams.servers().get(0);
        assertEquals("192.0.2.53", first.server());
        assertEquals("server-0", first.name());
        assertEquals("20 ms", first.typical());
        assertEquals("1,440", first.answered());
        assertEquals("0", first.failed());
        assertTrue(first.line().startsWith("M0.0,43.0 L"), "20 ms is 28 of 70 up: " + first.line());
        assertEquals("", first.failures());
        final UpstreamDay second = upstreams.servers().get(1);

        assertEquals("server-1", second.name());
        assertEquals("40 ms", second.typical());
        assertEquals("2", second.failed());
        assertEquals("M288.0,15.0 L288.0,15.0", second.line(), "the last point only, 56 of 70 up");
        assertEquals("M0.0,71.0 L0.0,71.0", second.failures(), "a dot at the foot of the first point");
        assertTrue(upstreams.summary().contains("192.0.2.54 40 ms, 2 of 17 questions failed"), upstreams.summary());
    }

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

}
