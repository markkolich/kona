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
 * One client's page.
 *
 * <p>{@code address}: its address. {@code name}: its name in the hosts file, or null.
 * {@code tiles}: its headline numbers. {@code day}: its last 24 hours, by where its queries
 * were answered. {@code recent}: its newest queries in the query log. {@code window}: what the
 * query log covers for it, e.g. "its last 230 queries". {@code topNames}: the names it asks
 * about most. {@code topBlocked}: the blocked names it asks about most.
 */
public record ClientDetail(
        String address,
        @Nullable String name,
        List<Tile> tiles,
        Day day,
        List<Query> recent,
        String window,
        @Nullable List<Top> topNames,
        @Nullable List<Top> topBlocked) implements ApiResponse {

    public ClientDetail {
        checkNotNull(address, "Address cannot be null.");
        checkNotNull(tiles, "Tiles cannot be null.");
        checkNotNull(day, "Day cannot be null.");
        checkNotNull(recent, "Recent cannot be null.");
        checkNotNull(window, "Window cannot be null.");
    }

}
