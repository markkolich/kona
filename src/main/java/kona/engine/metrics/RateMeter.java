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
import java.util.SplittableRandom;

/**
 * Queries per second, each second of the last minute, by where they were answered: here (the
 * hosts file, the cache, or not found locally), by upstream, or blocked. The overview's live chart,
 * as Espresso's {@code ThroughputMeter} is its live throughput chart. Also each minute of the last
 * 24 hours, the same way, for the overview's day chart (as Espresso's {@code TrafficHistory}), with
 * each minute's median upstream round trip. In memory only: all of it starts again from nothing when
 * Kona restarts.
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

    public static final long MINUTE_MILLIS = 60_000L;

    public static final int DAY_MINUTES = 24 * 60;

    /**
     * At most this many round trips are kept of a minute to take its median: past it, each new one
     * replaces a random one kept (a reservoir sample), so a busy minute costs no more memory.
     */
    /* package */ static final int MAX_SAMPLES_PER_MINUTE = 256;

    private static final long SECOND_MILLIS = 1_000L;
    private static final long NONE = -1L;
    private static final int SECONDS = 64;
    private static final int MINUTE = 60;

    private final long[][] counts_ = new long[Outcome.Series.values().length][SECONDS];

    /**
     * The absolute second ({@code now / 1000}) still being counted.
     */
    private final long[][] minutes_ = new long[Outcome.Series.values().length][DAY_MINUTES];
    private final long[] medianMicros_ = new long[DAY_MINUTES];
    private final long[] samples_ = new long[MAX_SAMPLES_PER_MINUTE];
    private final SplittableRandom random_ = new SplittableRandom();

    private long second_;
    private long minute_;
    private int sampled_;
    private long seen_;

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
     * Each minute of the last 24 hours, oldest first, the minute still under way last.
     *
     * @param minuteMillis how long each entry is
     * @param here queries answered here each minute
     * @param upstream queries answered by upstream each minute
     * @param blocked queries blocked each minute
     * @param upstreamMicros each minute's median upstream round trip, in microseconds, or -1 for a
     *     minute nothing was forwarded
     */
    public record Day(
            long minuteMillis,
            List<Long> here,
            List<Long> upstream,
            List<Long> blocked,
            List<Long> upstreamMicros) {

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
        minute_ = Math.floorDiv(now, MINUTE_MILLIS);
        Arrays.fill(medianMicros_, NONE);
    }

    public void add(
            final long now,
            final Outcome outcome) {
        advance(now);
        advanceMinutes(now);
        counts_[outcome.getSeries().ordinal()][slot(second_)]++;
        minutes_[outcome.getSeries().ordinal()][minuteSlot(minute_)]++;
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

    /**
     * A forwarded query's round trip to upstream, for this minute's median.
     */
    public void upstreamLatency(
            final long now,
            final long micros) {
        advanceMinutes(now);
        seen_++;
        if (sampled_ < MAX_SAMPLES_PER_MINUTE) {
            samples_[sampled_++] = micros;
            return;
        }
        final long replace = random_.nextLong(seen_);
        if (replace < MAX_SAMPLES_PER_MINUTE) {
            samples_[(int) replace] = micros;
        }
    }

    public Day day(
            final long now) {
        advanceMinutes(now);
        final List<List<Long>> series = Arrays.stream(Outcome.Series.values())
                .map(s -> {
                    final ImmutableList.Builder<Long> minutes = ImmutableList.builderWithExpectedSize(DAY_MINUTES);
                    for (long minute = minute_ - DAY_MINUTES + 1; minute <= minute_; minute++) {
                        minutes.add(minutes_[s.ordinal()][minuteSlot(minute)]);
                    }
                    return (List<Long>) minutes.build();
                })
                .collect(ImmutableList.toImmutableList());
        final ImmutableList.Builder<Long> latency = ImmutableList.builderWithExpectedSize(DAY_MINUTES);
        for (long minute = minute_ - DAY_MINUTES + 1; minute < minute_; minute++) {
            latency.add(medianMicros_[minuteSlot(minute)]);
        }
        // The minute under way, so far.
        latency.add(median());
        return new Day(MINUTE_MILLIS, series.get(Outcome.Series.HERE.ordinal()),
                series.get(Outcome.Series.UPSTREAM.ordinal()), series.get(Outcome.Series.BLOCKED.ordinal()),
                latency.build());
    }

    /**
     * Puts back a {@link Day} saved {@code elapsedMinutes} ago (minutes by the wall clock: Kona's
     * monotonic one starts again with the process), each minute that much further back, and what's
     * now older than 24 hours left out. The live last minute isn't kept.
     */
    public void restore(
            final Day day,
            final long now,
            final long elapsedMinutes) {
        advanceMinutes(now);
        if (day.here().size() != DAY_MINUTES || day.upstream().size() != DAY_MINUTES
                || day.blocked().size() != DAY_MINUTES || day.upstreamMicros().size() != DAY_MINUTES) {
            return;
        }
        for (int i = 0; i < DAY_MINUTES; i++) {
            final long minute = minute_ - elapsedMinutes - (DAY_MINUTES - 1 - i);
            if (minute <= minute_ - DAY_MINUTES || minute > minute_) {
                continue;
            }
            final int slot = minuteSlot(minute);
            minutes_[Outcome.Series.HERE.ordinal()][slot] += day.here().get(i);
            minutes_[Outcome.Series.UPSTREAM.ordinal()][slot] += day.upstream().get(i);
            minutes_[Outcome.Series.BLOCKED.ordinal()][slot] += day.blocked().get(i);
            // The minute under way keeps its own samples; one that has ended, its saved median.
            if (minute < minute_ && day.upstreamMicros().get(i) != NONE) {
                medianMicros_[slot] = day.upstreamMicros().get(i);
            }
        }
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

    private void advanceMinutes(
            final long now) {
        final long minute = Math.floorDiv(now, MINUTE_MILLIS);
        if (minute <= minute_) {
            return;
        }
        // The minute that just ended keeps its median; then the minutes skipped are cleared, at
        // most a whole day of them (which may include that one again, when it's that old).
        medianMicros_[minuteSlot(minute_)] = median();
        sampled_ = 0;
        seen_ = 0L;
        final long skipped = Math.min(minute - minute_, DAY_MINUTES);
        for (long m = minute - skipped + 1; m <= minute; m++) {
            for (final long[] series : minutes_) {
                series[minuteSlot(m)] = 0L;
            }
            medianMicros_[minuteSlot(m)] = NONE;
        }
        minute_ = minute;
    }

    private long median() {
        if (sampled_ == 0) {
            return NONE;
        }
        final long[] sorted = Arrays.copyOf(samples_, sampled_);
        Arrays.sort(sorted);
        return sorted[sampled_ / 2];
    }

    private static int minuteSlot(
            final long minute) {
        return (int) Math.floorMod(minute, (long) DAY_MINUTES);
    }

    private static int slot(
            final long second) {
        return (int) Math.floorMod(second, (long) SECONDS);
    }

}
