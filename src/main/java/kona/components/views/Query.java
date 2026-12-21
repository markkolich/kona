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
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * One query, for the query tables.
 *
 * <p>{@code seq}: its sequence number, for the live tail to ask for those after it.
 * {@code time}: when, "23:41:05". {@code client}: the client's address. {@code clientName}: the
 * client's name in the hosts file, without the local domain, or null. {@code transport}: "UDP"
 * or "TCP". {@code name}: the name asked about. {@code type}: its record type, "AAAA".
 * {@code outcome}: how it was answered: "hosts", "blocked", "local", "cached", "forwarded",
 * "blocked-upstream", "rebind", "failed" or "refused". {@code outcomeLabel}: the same in words.
 * {@code rcode}: the answer's response code, "NOERROR". {@code answers}: the answer's records,
 * briefly. {@code upstream}: the upstream server that answered, or null. {@code latency}: how
 * long the answer took, "12 ms". {@code detail}: why, for answers that aren't plain, or null.
 */
public record Query(
        long seq,
        String time,
        String client,
        @Nullable String clientName,
        String transport,
        @Nullable String name,
        String type,
        String outcome,
        String outcomeLabel,
        @Nullable String rcode,
        @Nullable List<String> answers,
        @Nullable String upstream,
        String latency,
        @Nullable String detail) {

    public Query {
        checkNotNull(time, "Time cannot be null.");
        checkNotNull(client, "Client cannot be null.");
        checkNotNull(transport, "Transport cannot be null.");
        checkNotNull(type, "Type cannot be null.");
        checkNotNull(outcome, "Outcome cannot be null.");
        checkNotNull(outcomeLabel, "Outcome label cannot be null.");
        checkNotNull(latency, "Latency cannot be null.");
    }

}
