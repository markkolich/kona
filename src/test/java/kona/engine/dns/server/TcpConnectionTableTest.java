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

package kona.engine.dns.server;

import com.google.common.net.InetAddresses;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class TcpConnectionTableTest {

    private static final InetAddress SLOW = InetAddresses.forString("192.168.77.20");
    private static final InetAddress BUSY = InetAddresses.forString("192.168.77.21");

    @Test
    public void closesTheMostConnectedClientsConnectionLongestWithoutAQueryTest() {
        final TcpConnectionTable<String> table = new TcpConnectionTable<>(4, 3);
        // The slow client's connection is the oldest, but the busy one has the most open.
        table.opened("slow", SLOW);
        table.opened("busy-1", BUSY);
        table.opened("busy-2", BUSY);
        table.opened("busy-3", BUSY);
        table.queried("busy-1");
        assertTrue(table.isFull());

        assertEquals("busy-2", table.toClose());
        // Still counted until it's closed, and never chosen twice.
        assertEquals(4, table.open());
        assertEquals("busy-3", table.toClose());
        table.closed("busy-2");
        table.closed("busy-3");
        assertEquals(2, table.open());
        assertFalse(table.isFull());

        // Once each client has one, the one longest without a query.
        assertEquals("slow", table.toClose());
    }

    @Test
    public void closesAForwardersConnectionsOnlyOnceNoOneElsesAreLeftTest() {
        final TcpConnectionTable<String> table = new TcpConnectionTable<>(3, 1);
        table.opened("forwarder-1", null);
        table.opened("forwarder-2", null);
        table.opened("slow", SLOW);

        assertEquals("slow", table.toClose());
        assertEquals("forwarder-1", table.toClose());
        assertEquals("forwarder-2", table.toClose());
        assertNull(table.toClose(), "every one closing already");
        assertEquals(3, table.open());
    }

    @Test
    public void countsEachClientsConnectionsButNoForwardersTest() {
        final TcpConnectionTable<String> table = new TcpConnectionTable<>(8, 2);
        table.opened("one", SLOW);
        assertFalse(table.isFullFor(SLOW, false));
        table.opened("two", SLOW);
        assertTrue(table.isFullFor(SLOW, false));
        assertFalse(table.isFullFor(BUSY, false));
        assertFalse(table.isFullFor(SLOW, true), "a forwarder isn't held to a share");

        table.closed("one");
        table.closed("one");
        assertFalse(table.isFullFor(SLOW, false));
        assertEquals(1, table.open(), "closed once, counted once");
        // A query on a connection already chosen to close doesn't bring it back.
        assertEquals("two", table.toClose());
        table.queried("two");
        assertNull(table.toClose());
    }

}
