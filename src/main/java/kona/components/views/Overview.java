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

import kona.entities.api.response.ApiResponse;

import javax.annotation.Nullable;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The overview.
 *
 * <p>{@code tiles}: the headline numbers. {@code day}: the last 24 hours' queries, by where
 * they were answered. {@code cache}: the last 24 hours' share of queries answered from the
 * cache. {@code upstreams}: the last 24 hours' response times of each upstream server.
 * {@code recent}: the newest queries. {@code window}: what the top lists cover, "the last
 * 10,000 queries". {@code topNames}: the names asked about most. {@code topBlocked}: the
 * blocked names asked about most. {@code topClients}: the clients that ask most.
 * {@code warnings}: anything wrong, e.g. a hosts file that couldn't be read. {@code uptime}:
 * how long Kona has been up, e.g. "3 days, 4 hours". {@code build}: the build running.
 */
public record Overview(
        String uptime,
        String build,
        List<Tile> tiles,
        Day day,
        CacheDay cache,
        UpstreamsDay upstreams,
        List<Query> recent,
        String window,
        @Nullable List<Top> topNames,
        @Nullable List<Top> topBlocked,
        @Nullable List<Top> topClients,
        List<String> warnings) implements ApiResponse {

    public Overview {
        checkNotNull(uptime, "Uptime cannot be null.");
        checkNotNull(build, "Build cannot be null.");
        checkNotNull(tiles, "Tiles cannot be null.");
        checkNotNull(day, "Day cannot be null.");
        checkNotNull(cache, "Cache cannot be null.");
        checkNotNull(upstreams, "Upstreams cannot be null.");
        checkNotNull(recent, "Recent cannot be null.");
        checkNotNull(window, "Window cannot be null.");
        checkNotNull(warnings, "Warnings cannot be null.");
    }

}
