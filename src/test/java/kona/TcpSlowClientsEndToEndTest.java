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

package kona;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TCP clients that would hold connections from everyone else: one that sends a query a byte now
 * and then, never finishing it, is closed {@code kona.dns.tcp.idle-timeout} after its first byte,
 * though the bytes reset the idle timeout; one slow but done in time is answered; and one client
 * may have only {@code kona.dns.tcp.max-connections-per-client} open at once.
 */
public final class TcpSlowClientsEndToEndTest extends AbstractTcpEndToEndTest {

    private static final long IDLE_TIMEOUT_MILLIS = 2_000L;
    private static final int PER_CLIENT = 2;

    private static final long TRICKLE_EVERY_MILLIS = 400L;
    private static final int TRICKLED_LENGTH = 64;
    private static final long PIECE_EVERY_MILLIS = 300L;

    public TcpSlowClientsEndToEndTest() {
        super("kona-test.conf");
    }

    @Override
    protected Map<String, String> systemProperties() {
        return ImmutableMap.of(
                "kona.dns.tcp.idle-timeout", IDLE_TIMEOUT_MILLIS + "ms",
                "kona.dns.tcp.max-connections", "16",
                "kona.dns.tcp.max-connections-per-client", String.valueOf(PER_CLIENT));
    }

    @Test
    public void closesAConnectionTricklingAQueryItNeverFinishesTest() throws Exception {
        try (Socket socket = connect()) {
            final OutputStream out = socket.getOutputStream();
            final long start = System.nanoTime();
            // A length of 64, then a byte every 400 ms: never quiet for the idle timeout, and never
            // a whole query.
            final Thread trickler = new Thread(() -> trickle(out));
            trickler.setDaemon(true);
            trickler.start();

            assertTrue(isClosed(socket), "closed while still trickling");
            final long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(millis >= IDLE_TIMEOUT_MILLIS - 200L && millis < IDLE_TIMEOUT_MILLIS + 1_500L,
                    "closed after " + millis + " ms");
            trickler.interrupt();
        }

        // Everyone else is answered.
        try (Socket other = connect()) {
            assertEquals(ImmutableList.of("192.168.77.10"), ask(other, 1, "foobar.home.foobar"));
        }
    }

    @Test
    public void answersAQueryThatArrivesInPiecesInTimeTest() throws Exception {
        final byte[] query = TestDns.query(2, "laptop.home.foobar", TestDns.A);
        final byte[] framed = new byte[query.length + 2];
        framed[0] = (byte) (query.length >>> 8);
        framed[1] = (byte) query.length;
        System.arraycopy(query, 0, framed, 2, query.length);
        try (Socket socket = connect()) {
            // In three pieces over 600 ms, well inside the 2 s it has.
            final OutputStream out = socket.getOutputStream();
            final int third = framed.length / 3;
            out.write(framed, 0, 1);
            out.flush();
            Thread.sleep(PIECE_EVERY_MILLIS);

            out.write(framed, 1, third);
            out.flush();
            Thread.sleep(PIECE_EVERY_MILLIS);

            out.write(framed, 1 + third, framed.length - 1 - third);
            out.flush();
            final DnsResponse answer = receive(socket);
            try {
                assertEquals(ImmutableList.of("192.168.77.11"), TestDns.answers(answer));
            } finally {
                answer.release();
            }

            // The next one has a deadline of its own, from its own first byte.
            Thread.sleep(IDLE_TIMEOUT_MILLIS - 500L);
            assertEquals(ImmutableList.of("192.168.77.10"), ask(socket, 3, "foobar.home.foobar"));
        }
    }

    @Test
    public void refusesAClientsConnectionsPastItsShareTest() throws Exception {
        awaitOpenConnections(0);
        final long refusedBefore = connections()[1];
        try (Socket first = connect(); Socket second = connect()) {
            assertEquals(ImmutableList.of("192.168.77.10"), ask(first, 10, "foobar.home.foobar"));
            assertEquals(ImmutableList.of("192.168.77.10"), ask(second, 11, "foobar.home.foobar"));

            try (Socket extra = connect()) {
                assertTrue(isClosed(extra), "one past the client's share, with room for more");
            }

            assertEquals(PER_CLIENT, connections()[0]);
            assertEquals(refusedBefore + 1L, connections()[1]);
            // Its others are unaffected, and closing one makes room for another.
            assertEquals(ImmutableList.of("192.168.77.11"), ask(second, 12, "laptop.home.foobar"));
            first.shutdownOutput();
            awaitOpenConnections(PER_CLIENT - 1);
            try (Socket another = connect()) {
                assertEquals(ImmutableList.of("192.168.77.10"), ask(another, 13, "foobar.home.foobar"));
                assertFalse(isClosedWithin(another));
            }
        }
    }

    private static void trickle(
            final OutputStream out) {
        try {
            out.write(new byte[] {0, TRICKLED_LENGTH});
            out.flush();
            for (int i = 0; i < TRICKLED_LENGTH; i++) {
                Thread.sleep(TRICKLE_EVERY_MILLIS);
                out.write(0);
                out.flush();
            }
        } catch (final IOException | InterruptedException e) {
            // Kona closed the connection, or the test is over.
        }
    }

}
