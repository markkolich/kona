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

package kona;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * TCP connections as resolvers use them (RFC 7766): several queries on one connection, answered
 * as each answer is ready rather than in order; a connection that goes quiet for
 * {@code kona.dns.tcp.idle-timeout} closed, while one in use stays open; and no more than
 * {@code kona.dns.tcp.max-connections} open at once.
 */
public final class TcpConnectionsEndToEndTest extends AbstractEndToEndTest {

    private static final long IDLE_TIMEOUT_MILLIS = 2_000L;
    private static final int MAX_CONNECTIONS = 3;

    // Longer than the idle timeout, so closing is the server's doing and not a read timing out.
    private static final int READ_TIMEOUT_MILLIS = 5_000;
    private static final long AWAIT_MILLIS = 3_000L;
    private static final int STILL_OPEN_MILLIS = 300;

    // Far more than socket buffers hold, which is all a client that reads nothing gets to write.
    private static final long FLOOD_BYTES = 64L * 1024L * 1024L;
    private static final int QUERIES_PER_WRITE = 1_000;

    public TcpConnectionsEndToEndTest() {
        super("kona-test.conf");
    }

    @Override
    protected Map<String, String> systemProperties() {
        return ImmutableMap.of(
                "kona.dns.tcp.idle-timeout", IDLE_TIMEOUT_MILLIS + "ms",
                "kona.dns.tcp.max-connections", String.valueOf(MAX_CONNECTIONS));
    }

    @Test
    public void answersSeveralQueriesOnOneConnectionAsEachIsReadyTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.later(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.80")), ImmutableList.of()), 300L));
        try (Socket socket = connect()) {
            // All three written before reading any answer: the first goes upstream, which takes a
            // while, and the other two are in the hosts file.
            send(socket, TestDns.query(80, "slow.example.com", TestDns.A));
            send(socket, TestDns.query(81, "laptop.home.foobar", TestDns.A));
            send(socket, TestDns.query(82, "foobar.home.foobar", TestDns.A));
            final List<Integer> ids = Lists.newArrayList();
            final List<List<String>> answers = Lists.newArrayList();
            for (int i = 0; i < 3; i++) {
                final DnsResponse response = receive(socket);
                try {
                    ids.add(response.id());
                    answers.add(TestDns.answers(response));
                } finally {
                    response.release();
                }
            }

            assertEquals(ImmutableList.of(81, 82, 80), ids, "the hosts file's answers before upstream's");
            assertEquals(ImmutableList.of(ImmutableList.of("192.168.77.11"), ImmutableList.of("192.168.77.10"),
                    ImmutableList.of("192.0.2.80")), answers);
            // And the connection is still good for more.
            assertEquals(ImmutableList.of("192.168.77.11"), ask(socket, 83, "laptop.home.foobar"));
        }

        assertEquals(1L, upstream_.count("slow.example.com"));
    }

    @Test
    public void closesConnectionsThatGoQuietTest() throws Exception {
        try (Socket silent = connect(); Socket busy = connect()) {
            // The busy connection asks something every 700 ms for longer than the idle timeout,
            // so it stays open; the silent one, which never asks anything, is closed meanwhile.
            long lastAnswer = 0L;
            for (int i = 0; i < 4; i++) {
                assertEquals(ImmutableList.of("192.168.77.10"), ask(busy, 90 + i, "foobar.home.foobar"));
                lastAnswer = System.nanoTime();
                Thread.sleep(700L);
            }

            assertTrue(isClosed(silent), "silent for longer than the idle timeout");
            // Then the busy one goes quiet too, and is closed after the idle timeout.
            assertTrue(isClosed(busy));
            final long quietMillis = (System.nanoTime() - lastAnswer) / 1_000_000L;
            assertTrue(quietMillis >= IDLE_TIMEOUT_MILLIS - 200L, "closed after " + quietMillis + " ms");
        }
    }

    @Test
    public void stopsReadingAClientThatDoesntReadItsAnswersTest() throws Exception {
        // Queries for a name in the hosts file as fast as they go, and not one answer read. Kona
        // answers each, but past its high water mark of unread answers reads none of the rest, so
        // the writes soon stall (where answers piling up in memory would let them run on), and with
        // nothing moving either way the idle timeout closes the connection.
        final byte[] query = TestDns.query(120, "foobar.home.foobar", TestDns.A);
        final int framed = query.length + 2;
        final byte[] queries = new byte[framed * QUERIES_PER_WRITE];
        for (int i = 0; i < QUERIES_PER_WRITE; i++) {
            queries[i * framed] = (byte) (query.length >>> 8);
            queries[i * framed + 1] = (byte) query.length;
            System.arraycopy(query, 0, queries, i * framed + 2, query.length);
        }

        final AtomicLong written = new AtomicLong();
        try (Socket socket = connect()) {
            final Thread writer = new Thread(() -> {
                try {
                    final OutputStream out = socket.getOutputStream();
                    while (written.get() < FLOOD_BYTES) {
                        out.write(queries);
                        written.addAndGet(queries.length);
                    }
                } catch (final IOException e) {
                    // Kona closed the connection.
                }
            });
            writer.start();
            writer.join(IDLE_TIMEOUT_MILLIS * 4);
            assertFalse(writer.isAlive(), "still writing after " + written.get() + " bytes: never closed");
            assertTrue(written.get() < FLOOD_BYTES, "read all " + written.get() + " bytes of queries");
        }

        // Everyone else is answered all the while.
        try (Socket other = connect()) {
            assertEquals(ImmutableList.of("192.168.77.11"), ask(other, 121, "laptop.home.foobar"));
        }
    }

    @Test
    public void refusesConnectionsPastTheLimitTest() throws Exception {
        awaitOpenConnections(0);
        final long refusedBefore = connections()[1];
        // MAX_CONNECTIONS of them.
        try (Socket first = connect(); Socket second = connect(); Socket third = connect()) {
            final List<Socket> sockets = ImmutableList.of(first, second, third);
            for (int i = 0; i < sockets.size(); i++) {
                // Answered, so the server has counted it.
                assertEquals(ImmutableList.of("192.168.77.10"), ask(sockets.get(i), 100 + i, "foobar.home.foobar"));
            }

            try (Socket extra = connect()) {
                assertTrue(isClosed(extra), "one past the limit");
            }

            assertEquals(MAX_CONNECTIONS, connections()[0]);
            assertEquals(refusedBefore + 1L, connections()[1]);
            // The others are unaffected, and closing one makes room for another.
            assertEquals(ImmutableList.of("192.168.77.11"), ask(second, 110, "laptop.home.foobar"));
            // The client hangs up (its FIN, as close sends; Netty then closes its side).
            first.shutdownOutput();
            awaitOpenConnections(MAX_CONNECTIONS - 1);
            try (Socket another = connect()) {
                assertEquals(ImmutableList.of("192.168.77.10"), ask(another, 111, "foobar.home.foobar"));
                assertFalse(isClosedWithin(another));
            }

            assertEquals(refusedBefore + 1L, connections()[1]);
        }
    }

    private Socket connect() throws IOException {
        final Socket socket = new Socket(dnsTcp_.getAddress(), dnsTcp_.getPort());
        socket.setSoTimeout(READ_TIMEOUT_MILLIS);

        return socket;
    }

    private static void send(
            final Socket socket,
            final byte[] query) throws IOException {
        final DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        out.writeShort(query.length);
        out.write(query);
        out.flush();
    }

    /**
     * Reads the next answer on {@code socket}. Release it when done.
     */
    private static DnsResponse receive(
            final Socket socket) throws IOException {
        final DataInputStream in = new DataInputStream(socket.getInputStream());
        final byte[] answer = new byte[in.readUnsignedShort()];
        in.readFully(answer);

        return TestDns.decode(answer);
    }

    /**
     * Asks for {@code name}'s A records on {@code socket} and returns the answer's addresses.
     */
    private static List<String> ask(
            final Socket socket,
            final int id,
            final String name) throws IOException {
        send(socket, TestDns.query(id, name, TestDns.A));
        final DnsResponse response = receive(socket);
        try {
            assertEquals(id, response.id());
            return TestDns.answers(response);
        } finally {
            response.release();
        }
    }

    /**
     * Whether the server closes {@code socket} within a moment; false if it's still open after it.
     */
    private static boolean isClosedWithin(
            final Socket socket) throws IOException {
        socket.setSoTimeout(STILL_OPEN_MILLIS);
        try {
            return isClosed(socket);
        } catch (final SocketTimeoutException e) {
            return false;
        } finally {
            socket.setSoTimeout(READ_TIMEOUT_MILLIS);
        }
    }

    /**
     * The TCP connections open now and refused since startup, from the diagnostics page's
     * "TCP connections" row ("3 open, 1 refused").
     */
    private long[] connections() throws Exception {
        for (final JsonNode row : getJson("/diagnostics").path("server")) {
            if ("TCP connections".equals(row.path("label").asText())) {
                final String[] words = row.path("value").asText().replace(",", "").split(" ");
                return new long[] {Long.parseLong(words[0]), Long.parseLong(words[2])};
            }
        }

        throw new AssertionError("no TCP connections row on the diagnostics page");
    }

    /**
     * Waits for the server to see connections the client closed (or it closed) as closed.
     */
    private void awaitOpenConnections(
            final long open) throws Exception {
        final long deadline = System.nanoTime() + AWAIT_MILLIS * 1_000_000L;
        while (connections()[0] != open) {
            if (System.nanoTime() > deadline) {
                fail("still " + connections()[0] + " TCP connections open, not " + open);
            }

            Thread.sleep(20L);
        }
    }

}
