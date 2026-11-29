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

import kona.engine.metrics.RateMeter;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The 24-hour charts, drawn here as SVG polylines so the front end only scales them to the page
 * (as Espresso's {@code Charts}): the overview's, from {@link RateMeter.Day}'s minutes, and each
 * client's, from its quarter hours. The query lines sum their buckets into the chart's points, all
 * on one scale; the overview's upstream latency is a line on a scale of its own.
 */
/* package */ final class Charts {

    /**
     * 96 points, a quarter of an hour each, in a 288 by 72 viewBox: as wide as the live chart above
     * it, and drawn as tall.
     */
    /* package */ static final View.Chart DAY_CHART = new View.Chart(96, 288, 72);

    /**
     * A client's row on the Clients page: the same points, half as tall.
     */
    /* package */ static final View.Chart CLIENT_ROW_CHART = new View.Chart(96, 288, 36);

    /**
     * Room above the highest latency point, so the dashed line doesn't run along the top.
     */
    private static final double LATENCY_HEADROOM = 1.25;

    private static final long NONE = -1L;

    private Charts() {
    }

    /**
     * The overview's chart: every query, and upstream's median round trip.
     */
    /* package */ static View.Day day(
            final RateMeter.Day day,
            final View.Chart chart) {
        return day(day.here(), day.upstream(), day.blocked(), day.upstreamMicros(), chart);
    }

    /**
     * A 24-hour chart of queries by where they were answered, each list the buckets of the last 24
     * hours oldest first; with {@code upstreamMicros} (each bucket's median round trip, or -1), a
     * dashed latency line too, else none.
     */
    /* package */ static View.Day day(
            final List<Long> hereBuckets,
            final List<Long> upstreamBuckets,
            final List<Long> blockedBuckets,
            final List<Long> upstreamMicros,
            final View.Chart chart) {
        final long[] here = downsample(hereBuckets, chart.points());
        final long[] upstream = downsample(upstreamBuckets, chart.points());
        final long[] blocked = downsample(blockedBuckets, chart.points());
        long peak = 0L;
        for (int i = 0; i < chart.points(); i++) {
            peak = Math.max(peak, Math.max(here[i], Math.max(upstream[i], blocked[i])));
        }
        final long totalHere = sum(hereBuckets);
        final long totalUpstream = sum(upstreamBuckets);
        final long totalBlocked = sum(blockedBuckets);
        long busiest = 0L;
        for (int i = 0; i < hereBuckets.size(); i++) {
            busiest = Math.max(busiest, hereBuckets.get(i) + upstreamBuckets.get(i) + blockedBuckets.get(i));
        }
        final String bucket = hereBuckets.size() > chart.points() ? "minute" : "quarter hour";
        final long[] latency = upstreamMicros == null ? new long[0] : medianPerPoint(upstreamMicros, chart.points());
        final long typical = upstreamMicros == null ? NONE : median(upstreamMicros);
        final String typicalLatency = typical == NONE ? "" : Formats.latency(typical);
        final String summary = "Last 24 hours: " + Formats.count(totalHere) + " queries answered here, "
                + Formats.count(totalUpstream) + " by upstream, " + Formats.count(totalBlocked) + " blocked"
                + (busiest > 0 ? "; busiest " + bucket + " " + Formats.count(busiest) + " queries" : "")
                + (typical == NONE ? "" : "; upstream typically answered in " + typicalLatency);
        return new View.Day(points(here, peak, chart), points(upstream, peak, chart), points(blocked, peak, chart),
                latencyLine(latency, chart), Formats.count(totalHere), Formats.count(totalUpstream),
                Formats.count(totalBlocked), typicalLatency, summary, chart);
    }

    /**
     * Sums the minutes into {@code count} points, the oldest first.
     */
    /* package */ static long[] downsample(
            final List<Long> minutes,
            final int count) {
        final long[] points = new long[count];
        final int perPoint = Math.max(1, minutes.size() / count);
        for (int i = 0; i < minutes.size(); i++) {
            points[Math.min(count - 1, i / perPoint)] += minutes.get(i);
        }
        return points;
    }

    /**
     * Each chart point's median of its buckets' medians, or -1 where none had one.
     */
    private static long[] medianPerPoint(
            final List<Long> buckets,
            final int points) {
        final long[] medians = new long[points];
        final int perPoint = Math.max(1, buckets.size() / points);
        for (int point = 0; point < points; point++) {
            final int from = point * perPoint;
            final int to = point == points - 1 ? buckets.size() : Math.min(buckets.size(), from + perPoint);
            medians[point] = median(buckets.subList(Math.min(from, to), to));
        }
        return medians;
    }

    /**
     * The median of the values that aren't -1, or -1 if none.
     */
    private static long median(
            final List<Long> values) {
        final long[] present = values.stream().mapToLong(Long::longValue).filter(v -> v != NONE).sorted().toArray();
        return present.length == 0 ? NONE : present[present.length / 2];
    }

    /**
     * A latency line: each point scaled to the highest (with headroom), and broken (a new subpath)
     * wherever there was none, so a quiet hour isn't drawn as zero. Empty if there's nothing.
     */
    private static String latencyLine(
            final long[] medians,
            final View.Chart chart) {
        final long highest = Arrays.stream(medians).max().orElse(NONE);
        if (highest == NONE) {
            return "";
        }
        final double height = chart.height() - 2.0;
        final double scale = Math.max(1L, highest) * LATENCY_HEADROOM;
        final double step = (double) chart.width() / (medians.length - 1);
        final StringBuilder sb = new StringBuilder(medians.length * 12);
        boolean drawing = false;
        for (int i = 0; i < medians.length; i++) {
            if (medians[i] == NONE) {
                drawing = false;
                continue;
            }
            final double y = 1.0 + height - medians[i] * height / scale;
            final String xy = String.format(Locale.US, "%.1f,%.1f", i * step, y);
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            // A point on its own is a zero-length segment, which the round line cap draws as a dot.
            sb.append(drawing ? "L" : "M").append(xy).append(drawing ? "" : " L" + xy);
            drawing = true;
        }
        return sb.toString();
    }

    private static long sum(
            final List<Long> values) {
        return values.stream().mapToLong(Long::longValue).sum();
    }

    private static String points(
            final long[] values,
            final long peak,
            final View.Chart chart) {
        // A 1 unit margin top and bottom, so a line at either edge isn't clipped.
        final double height = chart.height() - 2.0;
        final double step = (double) chart.width() / (values.length - 1);
        final StringBuilder sb = new StringBuilder(values.length * 10);
        for (int i = 0; i < values.length; i++) {
            final double y = 1.0 + height - (peak > 0 ? values[i] * height / peak : 0.0);
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format(Locale.US, "%.1f,%.1f", i * step, y));
        }
        return sb.toString();
    }

}
