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

    private static void add(
            final QueryLog log,
            final String name) {
        log.add(Instant.EPOCH, "127.0.0.1", "UDP", name, "A", Outcome.FORWARDED, "NOERROR", ImmutableList.of(),
                null, 0L, null);
    }

    private static List<String> names(
            final List<QueryLog.QueryEvent> events) {
        return events.stream().map(QueryLog.QueryEvent::name).toList();
    }

    @Test
    public void numbersEventsAndReturnsThoseAfterOne() {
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
    public void keepsOnlyTheLatest() {
        final QueryLog log = new QueryLog(3);
        for (final String name : ImmutableList.of("a", "b", "c", "d", "e")) {
            add(log, name);
        }
        assertEquals(ImmutableList.of("c", "d", "e"), names(log.all()));
        assertEquals(ImmutableList.of("c", "d", "e"), names(log.after(1L, 10)), "what's gone is gone");
        assertEquals(5L, log.all().get(2).seq());
    }

    @Test
    public void restoresQueriesAndCarriesOnTheirNumbers() {
        final QueryLog before = new QueryLog(10);
        for (int i = 0; i < 3; i++) {
            before.add(Instant.EPOCH, "192.168.1.11", "UDP", "foobar.example.com", "A", Outcome.FORWARDED,
                    "NOERROR", ImmutableList.of(), "192.0.2.53", 1_000L, null);
        }
        final QueryLog after = new QueryLog(10);
        after.restore(before.all());
        assertEquals(3, after.all().size());
        assertEquals(4L, after.add(Instant.EPOCH, "192.168.1.11", "UDP", "foobar.example.com", "A",
                Outcome.CACHED, "NOERROR", ImmutableList.of(), null, 100L, null).seq());
    }

}
