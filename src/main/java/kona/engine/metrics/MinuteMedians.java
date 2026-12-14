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
 * Each minute's median of some measure (a round trip, say) over the last 24 hours. A minute keeps
 * at most {@link #MAX_SAMPLES_PER_MINUTE} values to take its median from: past that, each new one
 * replaces a random one kept (a reservoir sample), so a busy minute costs no more memory. Once a
 * minute ends, only its median is kept.
 *
 * <p>Times are the event loop's monotonic milliseconds. Confined to the event loop.
 */
/* package */ final class MinuteMedians {

    /* package */ static final int MAX_SAMPLES_PER_MINUTE = 256;

    private static final long NONE = -1L;

    private final long[] medians_;
    private final long[] samples_;
    private final SplittableRandom random_;

    private long minute_;
    private int sampled_;
    private long seen_;

    /* package */ MinuteMedians(
            final long now) {
        medians_ = new long[RateMeter.DAY_MINUTES];
        samples_ = new long[MAX_SAMPLES_PER_MINUTE];
        random_ = new SplittableRandom();

        minute_ = Math.floorDiv(now, RateMeter.MINUTE_MILLIS);
        Arrays.fill(medians_, NONE);
    }

    /* package */ void add(
            final long now,
            final long value) {
        advance(now);
        seen_++;
        if (sampled_ < MAX_SAMPLES_PER_MINUTE) {
            samples_[sampled_++] = value;
            return;
        }

        final long replace = random_.nextLong(seen_);
        if (replace < MAX_SAMPLES_PER_MINUTE) {
            samples_[(int) replace] = value;
        }
    }

    /**
     * Each minute's median, oldest first, or -1 for a minute with none; the minute under way last,
     * its median so far.
     */
    /* package */ List<Long> day(
            final long now) {
        advance(now);
        final ImmutableList.Builder<Long> medians = ImmutableList.builderWithExpectedSize(RateMeter.DAY_MINUTES);
        for (long minute = minute_ - RateMeter.DAY_MINUTES + 1; minute < minute_; minute++) {
            medians.add(medians_[slot(minute)]);
        }

        medians.add(median());
        return medians.build();
    }

    /**
     * Puts back what {@link #day} gave {@code elapsedMinutes} ago, each minute that much further
     * back, what's now older than 24 hours left out. The minute under way keeps its own values;
     * one that has ended, its saved median, if it had one. Nothing, if it isn't a whole day.
     */
    /* package */ void restore(
            final List<Long> saved,
            final long now,
            final long elapsedMinutes) {
        advance(now);
        if (saved.size() != RateMeter.DAY_MINUTES) {
            return;
        }

        for (int i = 0; i < RateMeter.DAY_MINUTES; i++) {
            final long minute = minute_ - elapsedMinutes - (RateMeter.DAY_MINUTES - 1 - i);
            if (minute <= minute_ - RateMeter.DAY_MINUTES || minute >= minute_ || saved.get(i) == NONE) {
                continue;
            }

            medians_[slot(minute)] = saved.get(i);
        }
    }

    /**
     * Moves to {@code now}'s minute: the minute that just ended keeps its median, then the minutes
     * skipped are cleared, at most a whole day of them (which may include that one again, when
     * it's that old).
     */
    private void advance(
            final long now) {
        final long minute = Math.floorDiv(now, RateMeter.MINUTE_MILLIS);
        if (minute <= minute_) {
            return;
        }

        medians_[slot(minute_)] = median();
        sampled_ = 0;
        seen_ = 0L;
        final long skipped = Math.min(minute - minute_, RateMeter.DAY_MINUTES);
        for (long m = minute - skipped + 1; m <= minute; m++) {
            medians_[slot(m)] = NONE;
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

    private static int slot(
            final long minute) {
        return (int) Math.floorMod(minute, (long) RateMeter.DAY_MINUTES);
    }

}
