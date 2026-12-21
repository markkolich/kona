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
 * One client on the Clients page.
 *
 * <p>{@code address}: its address. {@code name}: its name in the hosts file, or null.
 * {@code lastSeen}: when it last asked, e.g. "Nov 29 15:02:05". {@code ago}: how long ago that
 * was, e.g. "12s ago". {@code queries}: its queries in the last 24 hours, e.g. "1,234".
 * {@code blockedShare}: the share of those blocked, e.g. "18%". {@code day}: its last 24 hours,
 * by where its queries were answered.
 */
public record ClientRow(
        String address,
        @Nullable String name,
        String lastSeen,
        String ago,
        String queries,
        String blockedShare,
        Day day) {

    public ClientRow {
        checkNotNull(address, "Address cannot be null.");
        checkNotNull(lastSeen, "Last seen cannot be null.");
        checkNotNull(ago, "Ago cannot be null.");
        checkNotNull(queries, "Queries cannot be null.");
        checkNotNull(blockedShare, "Blocked share cannot be null.");
        checkNotNull(day, "Day cannot be null.");
    }

}
