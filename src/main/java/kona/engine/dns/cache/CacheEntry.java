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

package kona.engine.dns.cache;

import kona.engine.dns.Message;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * A cached answer, and what has become of it.
 *
 * <p>{@code message}: the answer, its TTLs as stored. {@code storedMillis}: when it was stored.
 * {@code expiresMillis}: when it expires. {@code failedMillis}: when a question for it last
 * failed after it expired, or {@link Long#MIN_VALUE}. {@code prefetched}: whether it has been
 * refreshed ahead of time already.
 */
/* package */ record CacheEntry(
        Message message,
        long storedMillis,
        long expiresMillis,
        long failedMillis,
        boolean prefetched) {

    /* package */ CacheEntry {
        checkNotNull(message, "Message cannot be null.");
    }

    /**
     * An answer just stored: no question for it has failed, and it hasn't been refreshed.
     */
    /* package */ CacheEntry(
            final Message answer,
            final long stored,
            final long expires) {
        this(answer, stored, expires, Long.MIN_VALUE, false);
    }

}
