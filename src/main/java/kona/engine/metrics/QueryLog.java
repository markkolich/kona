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

package kona.engine.metrics;

import com.google.common.collect.ImmutableList;

import javax.annotation.Nullable;
import java.time.Instant;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The last {@code capacity} queries, newest last: what the live query page tails. Each gets the
 * next sequence number, so a page that has seen up to {@code n} asks for those after it. Fixed
 * size; saved across restarts by the state file ({@link #restore}).
 *
 * <p>Confined to the event loop.
 */
public final class QueryLog {

    private final QueryEvent[] ring_;
    private long next_;

    /**
     * One query, and how it was answered.
     *
     * <p>{@code seq}: its sequence number: one more than the query before. {@code time}: when it
     * arrived. {@code client}: the client's address. {@code transport}: "UDP" or "TCP".
     * {@code name}: the name asked about, lower case. {@code type}: its record type's name, e.g.
     * "AAAA". {@code outcome}: how it was answered. {@code rcode}: the answer's response code's
     * name, e.g. "NXDOMAIN". {@code answers}: the answer's records, briefly: addresses, or "CNAME
     * example.net", . {@code upstream}: the upstream server that answered, or null. {@code micros}:
     * how long it took to answer, in microseconds. {@code detail}: why, for answers that aren't
     * plain (blocked, refused, failed), or null.
     */
    public record QueryEvent(
            long seq,
            Instant time,
            String client,
            String transport,
            @Nullable String name,
            String type,
            Outcome outcome,
            @Nullable String rcode,
            @Nullable List<String> answers,
            @Nullable String upstream,
            long micros,
            @Nullable String detail) {

        public QueryEvent {
            checkNotNull(time, "Time cannot be null.");
            checkNotNull(client, "Client cannot be null.");
            checkNotNull(transport, "Transport cannot be null.");
            checkNotNull(type, "Type cannot be null.");
            checkNotNull(outcome, "Outcome cannot be null.");
        }

    }

    /**
     * A query to add, as {@link QueryEvent} has it but for the sequence number, which
     * {@link #add} gives it.
     */
    public record Query(
            Instant time,
            String client,
            String transport,
            @Nullable String name,
            String type,
            Outcome outcome,
            @Nullable String rcode,
            List<String> answers,
            @Nullable String upstream,
            long micros,
            @Nullable String detail) {

        public Query {
            checkNotNull(time, "Time cannot be null.");
            checkNotNull(client, "Client cannot be null.");
            checkNotNull(transport, "Transport cannot be null.");
            checkNotNull(type, "Type cannot be null.");
            checkNotNull(outcome, "Outcome cannot be null.");
            checkNotNull(answers, "Answers cannot be null.");
        }

    }

    public QueryLog(
            final int capacity) {
        next_ = 1L;

        ring_ = new QueryEvent[Math.max(1, capacity)];
    }

    /**
     * Adds a query as the next event, numbering it.
     *
     * <p>Returns the event as numbered.
     */
    public QueryEvent add(
            final Query query) {
        final QueryEvent event = new QueryEvent(next_, query.time(), query.client(), query.transport(), query.name(),
                query.type(), query.outcome(), query.rcode(), ImmutableList.copyOf(query.answers()), query.upstream(),
                query.micros(), query.detail());
        ring_[(int) (next_ % ring_.length)] = event;
        next_++;

        return event;
    }

    /**
     * Puts back what {@link #all} gave before a restart, keeping each query's sequence number, so
     * the numbers carry on from where they were. Into a larger log than the one saved, they leave
     * slots that nothing has filled yet, which {@link #after} skips.
     */
    public void restore(
            final List<QueryEvent> events) {
        for (final QueryEvent event : events) {
            ring_[(int) (event.seq() % ring_.length)] = event;
            next_ = Math.max(next_, event.seq() + 1);
        }
    }

    /**
     * The newest event's sequence number, or 0 before the first.
     */
    public long newest() {
        return next_ - 1;
    }

    /**
     * The events after {@code seq}, oldest first: at most the newest {@code limit} of them.
     */
    public List<QueryEvent> after(
            final long seq,
            final int limit) {
        final long oldestHeld = Math.max(1L, next_ - ring_.length);
        final long from = Math.max(Math.max(seq + 1, oldestHeld), next_ - Math.max(0, limit));
        final ImmutableList.Builder<QueryEvent> events = ImmutableList.builder();
        for (long s = from; s < next_; s++) {
            final QueryEvent event = ring_[(int) (s % ring_.length)];
            // Only the event numbered s: a slot holds nothing, or one from another lap, when the
            // log was restored from a smaller one or from a saved file with gaps in its numbers.
            if (event != null && event.seq() == s) {
                events.add(event);
            }
        }

        return events.build();
    }

    /**
     * Every event held, oldest first.
     */
    public List<QueryEvent> all() {
        return after(0L, ring_.length);
    }

    public int capacity() {
        return ring_.length;
    }

}
