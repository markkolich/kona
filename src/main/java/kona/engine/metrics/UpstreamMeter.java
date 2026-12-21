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
import com.google.common.collect.ImmutableMap;
import com.google.common.net.InetAddresses;

import javax.annotation.Nullable;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Each upstream server's last 24 hours, minute by minute: its median response time, how many
 * questions it answered, and how many it failed (an error answer, no answer in time, or a
 * connection that failed). Every question goes to every server, and each one's answer is timed,
 * the ones not used too, so a server that's slow or failing shows even while another answers
 * first. Saved across restarts ({@link #day}, {@link #restore}).
 *
 * <p>Times are the event loop's monotonic milliseconds. Confined to the event loop.
 */
public final class UpstreamMeter {

    private final List<String> servers_;
    private final List<MinuteMedians> micros_;
    private final long[][] answered_;
    private final long[][] failed_;

    private long minute_;

    /**
     * One server's day, each list oldest minute first.
     *
     * <p>{@code server}: which ({@link #name}). {@code micros}: each minute's median response time,
     * in microseconds, or -1 for a minute it answered nothing. {@code answered}: how many questions
     * it answered each minute. {@code failed}: how many it failed each minute.
     */
    public record Day(
            @Nullable String server,
            @Nullable List<Long> micros,
            @Nullable List<Long> answered,
            @Nullable List<Long> failed) {

    }

    /**
     * A meter for {@code servers}, in the order the forwarder numbers them.
     */
    public UpstreamMeter(
            final List<InetSocketAddress> servers,
            final long now) {
        servers_ = servers.stream().map(UpstreamMeter::name).collect(ImmutableList.toImmutableList());
        micros_ = servers.stream().map(s -> new MinuteMedians(now)).collect(ImmutableList.toImmutableList());
        answered_ = new long[servers.size()][RateMeter.DAY_MINUTES];
        failed_ = new long[servers.size()][RateMeter.DAY_MINUTES];
        minute_ = Math.floorDiv(now, RateMeter.MINUTE_MILLIS);
    }

    /**
     * What a server is called in what's saved: its address and port, "192.0.2.53:853".
     */
    public static String name(
            final InetSocketAddress server) {
        return InetAddresses.toUriString(server.getAddress()) + ":" + server.getPort();
    }

    /**
     * Server {@code server} answered a question, in {@code micros}.
     */
    public void answered(
            final int server,
            final long now,
            final long micros) {
        advance(now);
        answered_[server][slot(minute_)]++;
        micros_.get(server).add(now, micros);
    }

    /**
     * Server {@code server} failed a question.
     */
    public void failed(
            final int server,
            final long now) {
        advance(now);
        failed_[server][slot(minute_)]++;
    }

    public List<Day> day(
            final long now) {
        advance(now);
        final ImmutableList.Builder<Day> days = ImmutableList.builderWithExpectedSize(servers_.size());
        for (int i = 0; i < servers_.size(); i++) {
            final MinuteMedians micros = micros_.get(i);
            days.add(new Day(servers_.get(i), micros.day(now), minutes(answered_[i]), minutes(failed_[i])));
        }

        return days.build();
    }

    /**
     * Puts back what {@link #day} gave {@code elapsedMinutes} ago (by the wall clock), each minute
     * that much further back: each server's by its name, so a server no longer asked is left out.
     */
    public void restore(
            final List<Day> saved,
            final long now,
            final long elapsedMinutes) {
        advance(now);
        // A day saved without a server's name matches no server.
        final Map<String, Day> byServer = saved.stream()
                .filter(day -> day.server() != null)
                .collect(ImmutableMap.toImmutableMap(Day::server, Function.identity(), (first, second) -> second));
        for (int i = 0; i < servers_.size(); i++) {
            final Day day = byServer.get(servers_.get(i));
            if (day == null) {
                continue;
            }

            micros_.get(i).restore(day.micros(), now, elapsedMinutes);
            if (day.answered().size() == RateMeter.DAY_MINUTES && day.failed().size() == RateMeter.DAY_MINUTES) {
                restore(day.answered(), answered_[i], elapsedMinutes);
                restore(day.failed(), failed_[i], elapsedMinutes);
            }
        }
    }

    private void restore(
            final List<Long> saved,
            final long[] counts,
            final long elapsedMinutes) {
        for (int i = 0; i < RateMeter.DAY_MINUTES; i++) {
            final long minute = minute_ - elapsedMinutes - (RateMeter.DAY_MINUTES - 1 - i);
            if (minute > minute_ - RateMeter.DAY_MINUTES && minute <= minute_) {
                counts[slot(minute)] += saved.get(i);
            }
        }
    }

    private List<Long> minutes(
            final long... counts) {
        final ImmutableList.Builder<Long> minutes = ImmutableList.builderWithExpectedSize(RateMeter.DAY_MINUTES);
        for (long minute = minute_ - RateMeter.DAY_MINUTES + 1; minute <= minute_; minute++) {
            minutes.add(counts[slot(minute)]);
        }

        return minutes.build();
    }

    /**
     * Moves to {@code now}'s minute, clearing the minutes skipped, at most a whole day of them.
     */
    private void advance(
            final long now) {
        final long minute = Math.floorDiv(now, RateMeter.MINUTE_MILLIS);
        if (minute <= minute_) {
            return;
        }

        final long skipped = Math.min(minute - minute_, RateMeter.DAY_MINUTES);
        for (long m = minute - skipped + 1; m <= minute; m++) {
            for (int i = 0; i < servers_.size(); i++) {
                answered_[i][slot(m)] = 0L;
                failed_[i][slot(m)] = 0L;
            }
        }

        minute_ = minute;
    }

    private static int slot(
            final long minute) {
        return (int) Math.floorMod(minute, (long) RateMeter.DAY_MINUTES);
    }

}
