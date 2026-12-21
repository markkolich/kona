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

import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The cache page: what the cache holds, newest first.
 *
 * <p>{@code tiles}: the headline numbers, over everything held. {@code entries}: the newest
 * answers that match what was asked for, at most the limit asked for. {@code matched}: how many
 * answers match, of which {@code entries} are the newest. {@code held}: how many answers it
 * holds.
 */
public record Cache(
        List<Tile> tiles,
        List<CacheEntry> entries,
        int matched,
        int held) implements ApiResponse {

    public Cache {
        checkNotNull(tiles, "Tiles cannot be null.");
        checkNotNull(entries, "Entries cannot be null.");
    }

}
