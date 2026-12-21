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

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The overview's chart of what was answered without asking upstream: of the queries answered
 * from the hosts file, the cache (fresh or expired) or upstream, the share answered from the
 * cache, and the share from the hosts file.
 *
 * <p>{@code day}: the cache's share over the last 24 hours, e.g. "81%", or "–" for none.
 * {@code lastHour}: the cache's share over the last hour. {@code hostsDay}: the hosts file's
 * share over the last 24 hours. {@code hostsLastHour}: the hosts file's share over the last
 * hour. {@code line}: the cache's share each point, as an SVG path in {@code chart}'s viewBox:
 * 0 at the foot, 100% at the top, broken where there were none. {@code hostsLine}: the hosts
 * file's share each point, the same way. {@code summary}: the same in words, for screen
 * readers. {@code chart}: the chart's size.
 */
public record CacheDay(
        String day,
        String lastHour,
        String hostsDay,
        String hostsLastHour,
        String line,
        String hostsLine,
        String summary,
        Chart chart) {

    public CacheDay {
        checkNotNull(day, "Day cannot be null.");
        checkNotNull(lastHour, "Last hour cannot be null.");
        checkNotNull(hostsDay, "Hosts day cannot be null.");
        checkNotNull(hostsLastHour, "Hosts last hour cannot be null.");
        checkNotNull(line, "Line cannot be null.");
        checkNotNull(hostsLine, "Hosts line cannot be null.");
        checkNotNull(summary, "Summary cannot be null.");
        checkNotNull(chart, "Chart cannot be null.");
    }

}
