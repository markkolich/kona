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

import java.util.Arrays;
import java.util.List;

/**
 * Queries per second, each second of the last minute, by where they were answered: here (the
 * hosts file, the cache, or not found locally), by upstream, or blocked. The overview's live chart,
 * as Espresso's {@code ThroughputMeter} is its live throughput chart. In memory only.
 *
 * <p>Times are the event loop's monotonic milliseconds. Confined to the event loop.
 */
public final class RateMeter {

    /**
     * How many complete seconds {@link #live} returns: a minute for the live chart, and two more
     * for it to slide in from.
     */
    public static final int LIVE_SECONDS = 62;

    /**
     * The "now" rate is the average over this many complete seconds.
     */
    public static final int WINDOW_SECONDS = 5;

    private static final long SECOND_MILLIS = 1_000L;
    private static final int SECONDS = 64;
    private static final int MINUTE = 60;

    private final long[][] counts_ = new long[Outcome.Series.values().length][SECONDS];

    /**
     * The absolute second ({@code now / 1000}) still being counted.
     */
    private long second_;

    /**
     * Each of the last {@link #LIVE_SECONDS} complete seconds, oldest first, in queries.
     *
     * @param second the newest one's number, which goes up by one every second: how far the chart
     *     has moved since the last time
     * @param here answered from the hosts file or the cache, or not found locally
     * @param upstream answered by an upstream server (or failed there)
     * @param blocked blocked, by the hosts file or upstream
     */
    public record Live(
            long second,
            List<Long> here,
            List<Long> upstream,
            List<Long> blocked) {

    }

    /**
     * Queries in the last minute, and per second over the last {@link #WINDOW_SECONDS}.
     *
     * @param lastMinute queries in the last 60 complete seconds
     * @param perSecond queries per second, averaged over the last few seconds
     */
    public record Snapshot(
            long lastMinute,
            double perSecond) {

    }

    public RateMeter(
            final long now) {
        second_ = Math.floorDiv(now, SECOND_MILLIS);
    }

    public void add(
            final long now,
            final Outcome outcome) {
        advance(now);
        counts_[outcome.getSeries().ordinal()][slot(second_)]++;
    }

    public Live live(
            final long now) {
        advance(now);
        final List<List<Long>> series = Arrays.stream(Outcome.Series.values())
                .map(s -> {
                    final ImmutableList.Builder<Long> seconds = ImmutableList.builderWithExpectedSize(LIVE_SECONDS);
                    for (long second = second_ - LIVE_SECONDS; second < second_; second++) {
                        seconds.add(counts_[s.ordinal()][slot(second)]);
                    }
                    return (List<Long>) seconds.build();
                })
                .collect(ImmutableList.toImmutableList());
        return new Live(second_ - 1, series.get(Outcome.Series.HERE.ordinal()),
                series.get(Outcome.Series.UPSTREAM.ordinal()), series.get(Outcome.Series.BLOCKED.ordinal()));
    }

    public Snapshot snapshot(
            final long now) {
        advance(now);
        return new Snapshot(total(MINUTE), (double) total(WINDOW_SECONDS) / WINDOW_SECONDS);
    }

    /**
     * Every series' queries over the last {@code seconds} complete seconds.
     */
    private long total(
            final int seconds) {
        long total = 0L;
        for (final long[] series : counts_) {
            for (long second = second_ - seconds; second < second_; second++) {
                total += series[slot(second)];
            }
        }
        return total;
    }

    /**
     * Moves to {@code now}'s second, zeroing each second passed on the way.
     */
    private void advance(
            final long now) {
        final long second = Math.floorDiv(now, SECOND_MILLIS);
        if (second <= second_) {
            return;
        }
        if (second - second_ >= SECONDS) {
            for (final long[] series : counts_) {
                Arrays.fill(series, 0L);
            }
            second_ = second;
            return;
        }
        while (second_ < second) {
            second_++;
            for (final long[] series : counts_) {
                series[slot(second_)] = 0L;
            }
        }
    }

    private static int slot(
            final long second) {
        return (int) Math.floorMod(second, (long) SECONDS);
    }

}
