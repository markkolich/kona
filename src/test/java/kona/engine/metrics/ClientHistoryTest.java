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

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class ClientHistoryTest {

    private static final Instant FIRST = Instant.parse("2026-11-29T20:00:00Z");
    private static final Instant LATER = Instant.parse("2026-11-29T20:20:00Z");

    @Test
    public void countsEachClientsQuartersBySeriesTest() {
        final ClientHistory history = new ClientHistory();
        history.add(1_000L, FIRST, "192.168.77.11", Outcome.HOSTS);
        history.add(2_000L, FIRST, "192.168.77.11", Outcome.FORWARDED);
        history.add(ClientHistory.QUARTER_MILLIS + 1_000L, LATER, "192.168.77.11", Outcome.BLOCKED_UPSTREAM);
        history.add(3_000L, FIRST, "192.168.77.12", Outcome.CACHED);

        final ClientHistory.Snapshot foobar = history.snapshot(ClientHistory.QUARTER_MILLIS + 2_000L, "192.168.77.11")
                .orElseThrow();
        final int last = ClientHistory.QUARTERS - 1;
        assertEquals(ClientHistory.QUARTERS, foobar.hereQuarters().size());
        assertEquals(1L, foobar.hereQuarters().get(last - 1));
        assertEquals(1L, foobar.upstreamQuarters().get(last - 1));
        assertEquals(1L, foobar.blockedQuarters().get(last), "the quarter under way");
        assertEquals(3L, foobar.queries());
        assertEquals(3L, foobar.lastDay());
        assertEquals(FIRST, foobar.firstSeen());
        assertEquals(LATER, foobar.lastSeen());
        assertEquals(2, history.snapshots(0L).size());
        assertFalse(history.snapshot(0L, "192.168.77.99").isPresent());
    }

    @Test
    public void forgetsQuartersOlderThanADayButNotTheTotalsTest() {
        final ClientHistory history = new ClientHistory();
        history.add(0L, FIRST, "192.168.77.11", Outcome.FORWARDED);
        final long dayLater = ClientHistory.QUARTERS * ClientHistory.QUARTER_MILLIS;
        final ClientHistory.Snapshot later = history.snapshot(dayLater, "192.168.77.11").orElseThrow();
        assertEquals(0L, later.lastDay());
        assertEquals(1L, later.upstream(), "since Kona started");
    }

    @Test
    public void keepsTheClientsHeardFromMostRecentlyTest() {
        final ClientHistory history = new ClientHistory();
        for (int i = 0; i <= ClientHistory.MAX_CLIENTS; i++) {
            history.add(i, FIRST, "10.0." + (i / 256) + "." + (i % 256), Outcome.HOSTS);
            if (i == 10) {
                // The first client asks again, so it's no longer the one heard from longest ago.
                history.add(i, FIRST, "10.0.0.0", Outcome.HOSTS);
            }
        }

        assertEquals(ClientHistory.MAX_CLIENTS, history.size());
        assertTrue(history.snapshot(0L, "10.0.0.0").isPresent());
        assertFalse(history.snapshot(0L, "10.0.0.1").isPresent(), "the one heard from longest ago");
    }

    @Test
    public void restoresClientsMovedOnByTheQuartersDownTest() {
        final ClientHistory before = new ClientHistory();
        before.add(1_000L, FIRST, "192.168.77.11", Outcome.BLOCKED);
        before.add(2_000L, LATER, "192.168.77.11", Outcome.CACHED);

        // A new process, an hour (4 quarters) later by the wall clock.
        final ClientHistory after = new ClientHistory();
        after.restore(before.snapshots(3_000L), 9_000_000L, 4L);
        final ClientHistory.Snapshot client = after.snapshot(9_000_000L, "192.168.77.11").orElseThrow();
        final int last = ClientHistory.QUARTERS - 1;
        assertEquals(1L, client.blockedQuarters().get(last - 4));
        assertEquals(1L, client.hereQuarters().get(last - 4));
        assertEquals(2L, client.queries());
        assertEquals(FIRST, client.firstSeen());
        assertEquals(LATER, client.lastSeen());
    }

}
