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
 * One upstream server on the overview's chart of response times.
 *
 * <p>{@code server}: its address, e.g. "192.0.2.53". {@code name}: the CSS class its line and
 * key are drawn with, e.g. "server-0". {@code typical}: its median response time over the last
 * 24 hours, e.g. "21 ms", or "–". {@code answered}: how many questions it answered in the last
 * 24 hours. {@code failed}: how many it failed or answered with an error: no answer in time, a
 * failed connection, or SERVFAIL or REFUSED (which a broken domain gets from every server).
 * {@code line}: its median response time each point, as an SVG path on the chart's scale,
 * broken where it answered nothing. {@code failures}: a dot at the chart's foot for each point
 * it failed questions in, as an SVG path; empty for none.
 */
public record UpstreamDay(
        @Nullable String server,
        String name,
        String typical,
        String answered,
        String failed,
        String line,
        String failures) {

    public UpstreamDay {
        checkNotNull(name, "Name cannot be null.");
        checkNotNull(typical, "Typical cannot be null.");
        checkNotNull(answered, "Answered cannot be null.");
        checkNotNull(failed, "Failed cannot be null.");
        checkNotNull(line, "Line cannot be null.");
        checkNotNull(failures, "Failures cannot be null.");
    }

}
