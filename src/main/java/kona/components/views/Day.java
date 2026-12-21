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

import javax.annotation.Nullable;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Queries over the last 24 hours, by where they were answered, as the live chart counts them:
 * three polylines ("x,y x,y ...") in {@code chart}'s viewBox, on one scale so they compare.
 *
 * <p>{@code here}: the line of queries answered here (hosts file, cache, local names).
 * {@code upstream}: the line of queries answered by upstream. {@code blocked}: the line of
 * queries blocked, here or upstream. {@code latency}: upstream's median round trip, as an SVG
 * path on a scale of its own, broken where nothing was forwarded; empty for none (a client's
 * chart has none). {@code totalHere}: how many were answered here, e.g. "12,345".
 * {@code totalUpstream}: how many were answered by upstream. {@code totalBlocked}: how many
 * were blocked. {@code typicalLatency}: upstream's median round trip over the 24 hours, e.g.
 * "31 ms"; empty for none. {@code summary}: the totals and the busiest minute, in words, for
 * screen readers. {@code chart}: the chart's size.
 */
public record Day(
        @Nullable String here,
        @Nullable String upstream,
        @Nullable String blocked,
        String latency,
        String totalHere,
        String totalUpstream,
        String totalBlocked,
        String typicalLatency,
        String summary,
        Chart chart) {

    public Day {
        checkNotNull(latency, "Latency cannot be null.");
        checkNotNull(totalHere, "Total here cannot be null.");
        checkNotNull(totalUpstream, "Total upstream cannot be null.");
        checkNotNull(totalBlocked, "Total blocked cannot be null.");
        checkNotNull(typicalLatency, "Typical latency cannot be null.");
        checkNotNull(summary, "Summary cannot be null.");
        checkNotNull(chart, "Chart cannot be null.");
    }

}
