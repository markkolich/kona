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

import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The overview's chart of each upstream server's response time over the last 24 hours.
 *
 * <p>{@code servers}: each server, in the order they're configured. {@code scale}: the response
 * time at the top of the chart, e.g. "40 ms"; empty for none yet. Not shown on the page at
 * present. {@code summary}: every server's in words, for screen readers. {@code chart}: the
 * chart's size.
 */
public record UpstreamsDay(
        List<UpstreamDay> servers,
        String scale,
        String summary,
        Chart chart) {

    public UpstreamsDay {
        checkNotNull(servers, "Servers cannot be null.");
        checkNotNull(scale, "Scale cannot be null.");
        checkNotNull(summary, "Summary cannot be null.");
        checkNotNull(chart, "Chart cannot be null.");
    }

}
