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

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The 24-hour charts, drawn here as SVG polylines so the front end only scales them to the page:
 * the overview's, from {@link RateMeter.Day}'s minutes, and each client's, from its quarter hours.
 * The query lines sum their buckets into the chart's points, all on one scale; the overview's
 * upstream latency is a line on a scale of its own. Also the overview's share of queries answered
 * from the cache, and each upstream server's response time.
 */
/* package */ final class Charts {

    /**
     * 96 points, a quarter of an hour each, in a 288 by 72 viewBox: as wide as the live chart above
     * it, and drawn as tall.
     */
    /* package */ static final Chart DAY_CHART = new Chart(96, 288, 72);

    /**
     * A client's row on the Clients page: the same points, half as tall.
     */
    /* package */ static final Chart CLIENT_ROW_CHART = new Chart(96, 288, 36);

    /**
     * Room above the highest latency point, so the dashed line doesn't run along the top.
     */
    private static final double LATENCY_HEADROOM = 1.25;

    private static final long NONE = -1L;

    /**
     * Shares are drawn in tenths of a percent, so the line moves smoothly.
     */
    private static final long PER_MILLE = 1_000L;

    /**
     * How many CSS classes there are for upstream servers' lines ("server-0" ...): more servers
     * take them round again.
     */
    private static final int SERVER_CLASSES = 4;

    private static final int HOUR_MINUTES = 60;

    private Charts() {
    }

    /**
     * The overview's chart: every query, and upstream's median round trip.
     */
    /* package */ static Day day(
            final RateMeter.Day day,
            final Chart chart) {
        return day(day.here(), day.upstream(), day.blocked(), day.upstreamMicros(), chart);
    }

    /**
     * A 24-hour chart of queries by where they were answered, each list the buckets of the last 24
     * hours oldest first; with {@code upstreamMicros} (each bucket's median round trip, or -1), a
     * dashed latency line too, else none.
     */
    /* package */ static Day day(
            final List<Long> hereBuckets,
            final List<Long> upstreamBuckets,
            final List<Long> blockedBuckets,
            final List<Long> upstreamMicros,
            final Chart chart) {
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

        return new Day(points(here, peak, chart), points(upstream, peak, chart), points(blocked, peak, chart),
                latencyLine(latency, chart), Formats.count(totalHere), Formats.count(totalUpstream),
                Formats.count(totalBlocked), typicalLatency, summary, chart);
    }

    /**
     * The overview's chart of where answers came from without asking upstream: of the queries
     * answered from the hosts file, the cache or upstream, the share the cache answered, and the
     * share the hosts file did, each from 0 (the foot) to 100% (the top), broken where there were
     * none.
     */
    /* package */ static CacheDay cacheDay(
            final RateMeter.Day day,
            final Chart chart) {
        final long[] cached = downsample(day.fromCache(), chart.points());
        final long[] hosts = downsample(day.fromHosts(), chart.points());
        final long[] upstream = downsample(day.fromUpstream(), chart.points());
        final long[] cacheShares = new long[chart.points()];
        final long[] hostsShares = new long[chart.points()];
        for (int i = 0; i < cacheShares.length; i++) {
            final long total = cached[i] + hosts[i] + upstream[i];
            cacheShares[i] = total == 0 ? NONE : cached[i] * PER_MILLE / total;
            hostsShares[i] = total == 0 ? NONE : hosts[i] * PER_MILLE / total;
        }

        final Shares whole = shares(day, 0);
        final Shares hour = shares(day, Math.max(0, day.fromCache().size() - HOUR_MINUTES));
        final String summary = whole.total() == 0 ? "Last 24 hours: nothing answered from here or upstream yet"
                : "Last 24 hours: of " + Formats.count(whole.total()) + " queries answered, " + whole.cache()
                + " from the cache and " + whole.hosts() + " from the hosts file; in the last hour, "
                + hour.cache() + " and " + hour.hosts();

        return new CacheDay(whole.cache(), hour.cache(), whole.hosts(), hour.hosts(),
                line(cacheShares, PER_MILLE, chart), line(hostsShares, PER_MILLE, chart), summary, chart);
    }

    /**
     * Of the queries answered from the hosts file, the cache or upstream, from minute {@code from}
     * on, the shares from the cache and the hosts file, e.g. "81%", or "–" for none.
     */
    private record Shares(
            long total,
            String cache,
            String hosts) {

        private Shares {
            checkNotNull(cache, "Cache cannot be null.");
            checkNotNull(hosts, "Hosts cannot be null.");
        }

    }

    /**
     * The overview's chart of each upstream server's median response time, all on one scale, with
     * a dot at the foot for each point it failed questions in.
     *
     * <p>{@code servers}: what each server is called on the page, in {@code days}' order.
     */
    /* package */ static UpstreamsDay upstreamsDay(
            final List<UpstreamMeter.Day> days,
            final List<String> servers,
            final Chart chart) {
        final List<long[]> medians = days.stream()
                .map(d -> medianPerPoint(d.micros(), chart.points()))
                .collect(ImmutableList.toImmutableList());
        final long highest = medians.stream().flatMapToLong(Arrays::stream).max().orElse(NONE);
        final double scale = Math.max(1L, highest) * LATENCY_HEADROOM;
        final ImmutableList.Builder<UpstreamDay> lines = ImmutableList.builderWithExpectedSize(days.size());
        final StringBuilder summary = new StringBuilder("Last 24 hours, each upstream server's median response time");
        for (int i = 0; i < days.size(); i++) {
            final UpstreamMeter.Day day = days.get(i);
            final long typical = median(day.micros());
            final long answered = sum(day.answered());
            final long failed = sum(day.failed());
            final String server = i < servers.size() ? servers.get(i) : day.server();
            final String typicalLatency = typical == NONE ? "–" : Formats.latency(typical);
            summary.append(i == 0 ? ": " : "; ").append(server).append(' ').append(typicalLatency).append(", ")
                    .append(Formats.count(failed))
                    .append(" of ")
                    .append(Formats.count(answered + failed))
                    .append(" questions failed");
            lines.add(new UpstreamDay(server, "server-" + i % SERVER_CLASSES, typicalLatency,
                    Formats.count(answered), Formats.count(failed), line(medians.get(i), scale, chart),
                    footDots(downsample(day.failed(), chart.points()), chart)));
        }

        return new UpstreamsDay(lines.build(), highest == NONE ? "" : Formats.latency(Math.round(scale)),
                summary.toString(), chart);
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

    private static Shares shares(
            final RateMeter.Day day,
            final int from) {
        final long cached = sumFrom(day.fromCache(), from);
        final long hosts = sumFrom(day.fromHosts(), from);
        final long total = cached + hosts + sumFrom(day.fromUpstream(), from);

        return new Shares(total, total == 0 ? "–" : Formats.share(cached, total),
                total == 0 ? "–" : Formats.share(hosts, total));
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
     * A latency line: each point scaled to the highest (with headroom). Empty if there's nothing.
     */
    private static String latencyLine(
            final long[] medians,
            final Chart chart) {
        final long highest = Arrays.stream(medians).max().orElse(NONE);
        if (highest == NONE) {
            return "";
        }

        return line(medians, Math.max(1L, highest) * LATENCY_HEADROOM, chart);
    }

    /**
     * A dot at the foot of the chart for each point that isn't 0; empty if none.
     */
    private static String footDots(
            final long[] counts,
            final Chart chart) {
        final double step = (double) chart.width() / (counts.length - 1);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > 0) {
                final String xy = String.format(Locale.US, "%.1f,%.1f", i * step, chart.height() - 1.0);
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }

                // A zero-length segment, which the round line cap draws as a dot.
                sb.append('M').append(xy).append(" L").append(xy);
            }
        }

        return sb.toString();
    }

    /**
     * A line as an SVG path, {@code scale} at the top and 0 at the foot, broken (a new subpath)
     * wherever a point is -1, so a quiet hour isn't drawn as zero. Empty if every point is -1.
     */
    private static String line(
            final long[] values,
            final double scale,
            final Chart chart) {
        final double height = chart.height() - 2.0;
        final double step = (double) chart.width() / (values.length - 1);
        final StringBuilder sb = new StringBuilder(values.length * 12);
        boolean drawing = false;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == NONE) {
                drawing = false;
                continue;
            }

            final double y = 1.0 + height - values[i] * height / scale;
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

    /**
     * The sum of {@code values} from index {@code from} to the end; nothing if it starts past the end.
     */
    private static long sumFrom(
            final List<Long> values,
            final int from) {
        final int size = values.size();
        return sum(values.subList(Math.min(from, size), size));
    }

    private static String points(
            final long[] values,
            final long peak,
            final Chart chart) {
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
