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

import com.google.common.collect.ImmutableList;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Queries per second, each second of the last minute, by where they were answered: here (the
 * hosts file, the cache, or not found locally), by upstream, or blocked: the overview's live chart.
 * Also each minute of the last 24 hours, the same way, for the overview's day chart, with each
 * minute's median upstream round trip, and of the queries given an answer from the hosts file, the
 * cache or upstream, how many came from each. The day is saved across restarts
 * ({@link #day}, {@link #restore}); the live last minute isn't.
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
     * At most this many round trips are kept of a minute to take its median ({@link MinuteMedians}).
     */
    /* package */ static final int MAX_SAMPLES_PER_MINUTE = MinuteMedians.MAX_SAMPLES_PER_MINUTE;

    private static final long SECOND_MILLIS = 1_000L;
    private static final int SECONDS = 64;
    private static final int MINUTE = 60;

    private final long[][] counts_;

    /**
     * The absolute second ({@code now / 1000}) still being counted.
     */
    private final long[][] minutes_;
    private final long[] fromCache_;
    private final long[] fromUpstream_;
    private final long[] fromHosts_;
    private final MinuteMedians upstreamMicros_;

    private long second_;
    private long minute_;

    /**
     * Each of the last {@link #LIVE_SECONDS} complete seconds, oldest first, in queries.
     *
     * <p>{@code second}: the newest one's number, which goes up by one every second: how far the
     * chart has moved since the last time. {@code here}: answered from the hosts file or the cache,
     * or not found locally. {@code upstream}: answered by an upstream server (or failed there).
     * {@code blocked}: blocked, by the hosts file or upstream.
     */
    public record Live(
            long second,
            List<Long> here,
            List<Long> upstream,
            List<Long> blocked) {

        public Live {
            checkNotNull(here, "Here cannot be null.");
            checkNotNull(upstream, "Upstream cannot be null.");
            checkNotNull(blocked, "Blocked cannot be null.");
        }

    }

    /**
     * Each minute of the last 24 hours, oldest first, the minute still under way last.
     *
     * <p>{@code minuteMillis}: how long each entry is. {@code here}: queries answered here each
     * minute. {@code upstream}: queries answered by upstream each minute. {@code blocked}: queries
     * blocked each minute. {@code upstreamMicros}: each minute's median upstream round trip, in
     * microseconds, or -1 for a minute nothing was forwarded. {@code fromCache}: queries answered
     * from the cache each minute, fresh or expired. {@code fromUpstream}: queries answered by
     * upstream each minute, or failed there. {@code fromHosts}: queries answered from the hosts
     * file each minute (not blocked there).
     */
    public record Day(
            long minuteMillis,
            @Nullable List<Long> here,
            @Nullable List<Long> upstream,
            @Nullable List<Long> blocked,
            @Nullable List<Long> upstreamMicros,
            @Nullable List<Long> fromCache,
            @Nullable List<Long> fromUpstream,
            @Nullable List<Long> fromHosts) {

    }

    /**
     * Queries in the last minute, and per second over the last {@link #WINDOW_SECONDS}.
     *
     * <p>{@code lastMinute}: queries in the last 60 complete seconds. {@code perSecond}: queries
     * per second, averaged over the last few seconds.
     */
    public record Snapshot(
            long lastMinute,
            double perSecond) {

    }

    public RateMeter(
            final long now) {
        counts_ = new long[Outcome.Series.values().length][SECONDS];
        minutes_ = new long[Outcome.Series.values().length][DAY_MINUTES];
        fromCache_ = new long[DAY_MINUTES];
        fromUpstream_ = new long[DAY_MINUTES];
        fromHosts_ = new long[DAY_MINUTES];

        second_ = Math.floorDiv(now, SECOND_MILLIS);
        minute_ = Math.floorDiv(now, MINUTE_MILLIS);
        upstreamMicros_ = new MinuteMedians(now);
    }

    public void add(
            final long now,
            final Outcome outcome) {
        advance(now);
        advanceMinutes(now);
        counts_[outcome.getSeries().ordinal()][slot(second_)]++;
        minutes_[outcome.getSeries().ordinal()][minuteSlot(minute_)]++;
        if (outcome == Outcome.HOSTS) {
            fromHosts_[minuteSlot(minute_)]++;
        }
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
        upstreamMicros_.add(now, micros);
    }

    /**
     * A query that needed an answer from outside was answered: from the cache, or by upstream.
     */
    public void answered(
            final long now,
            final boolean fromCache) {
        advanceMinutes(now);
        (fromCache ? fromCache_ : fromUpstream_)[minuteSlot(minute_)]++;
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

        return new Day(MINUTE_MILLIS, series.get(Outcome.Series.HERE.ordinal()),
                series.get(Outcome.Series.UPSTREAM.ordinal()), series.get(Outcome.Series.BLOCKED.ordinal()),
                upstreamMicros_.day(now), minutes(fromCache_), minutes(fromUpstream_), minutes(fromHosts_));
    }

    /**
     * Puts back a {@link Day} saved {@code elapsedMinutes} ago (minutes by the wall clock: Kona's
     * monotonic one starts again with the process), each minute that much further back, and what's
     * now older than 24 hours left out. The live last minute isn't kept. A part that isn't a whole
     * day is left out (one saved before it was kept, say).
     */
    public void restore(
            final Day day,
            final long now,
            final long elapsedMinutes) {
        advanceMinutes(now);
        if (day.here().size() == DAY_MINUTES && day.upstream().size() == DAY_MINUTES
                && day.blocked().size() == DAY_MINUTES) {
            restoreMinutes(day.here(), minutes_[Outcome.Series.HERE.ordinal()], elapsedMinutes);
            restoreMinutes(day.upstream(), minutes_[Outcome.Series.UPSTREAM.ordinal()], elapsedMinutes);
            restoreMinutes(day.blocked(), minutes_[Outcome.Series.BLOCKED.ordinal()], elapsedMinutes);
        }

        if (day.fromCache().size() == DAY_MINUTES && day.fromUpstream().size() == DAY_MINUTES) {
            restoreMinutes(day.fromCache(), fromCache_, elapsedMinutes);
            restoreMinutes(day.fromUpstream(), fromUpstream_, elapsedMinutes);
        }

        if (day.fromHosts().size() == DAY_MINUTES) {
            restoreMinutes(day.fromHosts(), fromHosts_, elapsedMinutes);
        }

        upstreamMicros_.restore(day.upstreamMicros(), now, elapsedMinutes);
    }

    public Snapshot snapshot(
            final long now) {
        advance(now);
        return new Snapshot(total(MINUTE), (double) total(WINDOW_SECONDS) / WINDOW_SECONDS);
    }

    private List<Long> minutes(
            final long... counts) {
        final ImmutableList.Builder<Long> minutes = ImmutableList.builderWithExpectedSize(DAY_MINUTES);
        for (long minute = minute_ - DAY_MINUTES + 1; minute <= minute_; minute++) {
            minutes.add(counts[minuteSlot(minute)]);
        }

        return minutes.build();
    }

    private void restoreMinutes(
            final List<Long> saved,
            final long[] counts,
            final long elapsedMinutes) {
        for (int i = 0; i < DAY_MINUTES; i++) {
            final long minute = minute_ - elapsedMinutes - (DAY_MINUTES - 1 - i);
            if (minute > minute_ - DAY_MINUTES && minute <= minute_) {
                counts[minuteSlot(minute)] += saved.get(i);
            }
        }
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

        // The minutes skipped are cleared, at most a whole day of them.
        final long skipped = Math.min(minute - minute_, DAY_MINUTES);
        for (long m = minute - skipped + 1; m <= minute; m++) {
            for (final long[] series : minutes_) {
                series[minuteSlot(m)] = 0L;
            }

            fromCache_[minuteSlot(m)] = 0L;
            fromUpstream_[minuteSlot(m)] = 0L;
            fromHosts_[minuteSlot(m)] = 0L;
        }

        minute_ = minute;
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
