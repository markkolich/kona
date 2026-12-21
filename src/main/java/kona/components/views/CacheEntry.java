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
 * One answer in the cache, for the cache page.
 *
 * <p>{@code id}: what it's cached under, unique on the page: the name, type and flags.
 * {@code name}: the name it answers. {@code type}: its record type, "AAAA". {@code flags}: what
 * the client's query had that the copy is cached under: "DNSSEC", "CD". {@code kind}: what it
 * is: "answer", "blocked-upstream", "rebind" or "negative". {@code kindLabel}: the same in
 * words: "not found" or "no records" for a negative answer. {@code rcode}: its response code,
 * "NOERROR". {@code answers}: its records, briefly. {@code added}: when it was cached, "Dec 8
 * 11:02:05". {@code age}: how long ago that was, "12m 03s ago". {@code expires}: when it
 * expires, "in 47m 12s", or expired, "3m 05s ago". {@code expired}: whether it has expired, and
 * is kept to be served stale. {@code refreshing}: whether a refresh ahead of its expiry has
 * been sent.
 */
public record CacheEntry(
        String id,
        String name,
        String type,
        List<String> flags,
        String kind,
        String kindLabel,
        String rcode,
        List<String> answers,
        String added,
        String age,
        String expires,
        boolean expired,
        boolean refreshing) {

    public CacheEntry {
        checkNotNull(id, "ID cannot be null.");
        checkNotNull(name, "Name cannot be null.");
        checkNotNull(type, "Type cannot be null.");
        checkNotNull(flags, "Flags cannot be null.");
        checkNotNull(kind, "Kind cannot be null.");
        checkNotNull(kindLabel, "Kind label cannot be null.");
        checkNotNull(rcode, "Rcode cannot be null.");
        checkNotNull(answers, "Answers cannot be null.");
        checkNotNull(added, "Added cannot be null.");
        checkNotNull(age, "Age cannot be null.");
        checkNotNull(expires, "Expires cannot be null.");
    }

}
