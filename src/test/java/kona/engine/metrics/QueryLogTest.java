/*
 * Copyright (c) 2026 Mark S. Kolich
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
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class QueryLogTest {

    @Test
    public void numbersEventsAndReturnsThoseAfterOneTest() {
        final QueryLog log = new QueryLog(10);
        assertEquals(0L, log.newest());
        add(log, "a");
        add(log, "b");
        add(log, "c");
        assertEquals(3L, log.newest());
        assertEquals(ImmutableList.of("b", "c"), names(log.after(1L, 10)), "oldest first");
        assertEquals(ImmutableList.of("c"), names(log.after(0L, 1)), "the newest, at most limit");
        assertEquals(ImmutableList.of(), names(log.after(3L, 10)));
    }

    @Test
    public void keepsOnlyTheLatestTest() {
        final QueryLog log = new QueryLog(3);
        for (final String name : ImmutableList.of("a", "b", "c", "d", "e")) {
            add(log, name);
        }

        assertEquals(ImmutableList.of("c", "d", "e"), names(log.all()));
        assertEquals(ImmutableList.of("c", "d", "e"), names(log.after(1L, 10)), "what's gone is gone");
        assertEquals(5L, log.all().get(2).seq());
    }

    @Test
    public void restoresQueriesAndCarriesOnTheirNumbersTest() {
        final QueryLog before = new QueryLog(10);
        for (int i = 0; i < 3; i++) {
            before.add(new QueryLog.Query(Instant.EPOCH, "192.168.77.11", "UDP", "foobar.example.com", "A",
                    Outcome.FORWARDED, "NOERROR", ImmutableList.of(), "192.0.2.53", 1_000L, null));
        }

        final QueryLog after = new QueryLog(10);
        after.restore(before.all());
        assertEquals(3, after.all().size());
        assertEquals(4L, after.add(new QueryLog.Query(Instant.EPOCH, "192.168.77.11", "UDP", "foobar.example.com",
                "A", Outcome.CACHED, "NOERROR", ImmutableList.of(), null, 100L, null)).seq());
    }

    /**
     * Restored into a larger log (its size raised across a restart), the queries leave slots
     * nothing has filled, which must be skipped rather than read.
     */
    @Test
    public void restoresIntoALargerLogTest() {
        final QueryLog before = new QueryLog(3);
        for (final String name : ImmutableList.of("a", "b", "c", "d", "e")) {
            add(before, name);
        }

        final QueryLog after = new QueryLog(10);
        after.restore(before.all());
        assertEquals(ImmutableList.of("c", "d", "e"), names(after.all()));
        assertEquals(ImmutableList.of("d", "e"), names(after.after(3L, 10)));
        assertEquals(5L, after.newest());
        add(after, "f");
        assertEquals(ImmutableList.of("c", "d", "e", "f"), names(after.all()));
    }

    /**
     * A saved file with gaps in its numbers puts two queries a lap apart in one slot: only the
     * one numbered for it is read back.
     */
    @Test
    public void readsBackOnlyTheQueryNumberedForEachSlotTest() {
        final QueryLog before = new QueryLog(10);
        add(before, "a");
        final QueryLog.QueryEvent first = before.all().get(0);
        final QueryLog after = new QueryLog(4);
        after.restore(ImmutableList.of(first, new QueryLog.QueryEvent(first.seq() + 4L, first.time(),
                first.client(), first.transport(), "b", first.type(), first.outcome(), first.rcode(),
                first.answers(), first.upstream(), first.micros(), first.detail())));
        assertEquals(ImmutableList.of("b"), names(after.all()));
    }

    private static void add(
            final QueryLog log,
            final String name) {
        log.add(new QueryLog.Query(Instant.EPOCH, "127.0.0.1", "UDP", name, "A", Outcome.FORWARDED, "NOERROR",
                ImmutableList.of(), null, 0L, null));
    }

    private static List<String> names(
            final List<QueryLog.QueryEvent> events) {
        return events.stream()
                .map(QueryLog.QueryEvent::name)
                .collect(ImmutableList.toImmutableList());
    }

}
