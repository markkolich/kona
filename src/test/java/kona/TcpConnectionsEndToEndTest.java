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
import com.google.common.collect.Lists;
import com.google.common.io.Closer;
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TCP connections as resolvers use them (RFC 7766): several queries on one connection, answered
 * as each answer is ready rather than in order; a connection that goes quiet for
 * {@code kona.dns.tcp.idle-timeout} closed, while one in use stays open; and no more than
 * {@code kona.dns.tcp.max-connections} open at once. The tests connect from 127.0.0.1, here a
 * forwarder in {@code kona.dns.client-subnet-from}, which isn't held to one client's share of the
 * connections ({@code max-connections-per-client} of 1): it gets all of them.
 */
public final class TcpConnectionsEndToEndTest extends AbstractTcpEndToEndTest {

    private static final long IDLE_TIMEOUT_MILLIS = 2_000L;
    private static final int MAX_CONNECTIONS = 3;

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
                "kona.dns.tcp.max-connections", String.valueOf(MAX_CONNECTIONS),
                "kona.dns.tcp.max-connections-per-client", "1",
                "kona.dns.client-subnet-from.0", "127.0.0.1/32");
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
    public void closesTheConnectionLongestWithoutAQueryToLetAnotherInTest() throws Exception {
        awaitOpenConnections(0);
        final long[] before = connections();
        // MAX_CONNECTIONS of them, each asking something, the first again last: so the second has
        // gone longest without a query.
        try (Socket first = connect(); Socket second = connect(); Socket third = connect()) {
            final List<Socket> sockets = ImmutableList.of(first, second, third, first);
            for (int i = 0; i < sockets.size(); i++) {
                assertEquals(ImmutableList.of("192.168.77.10"), ask(sockets.get(i), 100 + i, "foobar.home.foobar"));
            }

            // One past the limit is let in, in the second's place.
            try (Socket extra = connect()) {
                assertEquals(ImmutableList.of("192.168.77.11"), ask(extra, 110, "laptop.home.foobar"));
                assertTrue(isClosed(second), "closed to make room");
                assertFalse(isClosedWithin(first));
                assertEquals(ImmutableList.of("192.168.77.10"), ask(third, 111, "foobar.home.foobar"));
                awaitOpenConnections(MAX_CONNECTIONS);
            }

            final long[] after = connections();
            assertEquals(before[1], after[1], "none refused");
            assertEquals(before[2] + 1L, after[2]);
        }
    }

    @Test
    public void connectionsThatNeverFinishAQueryCantKeepEveryoneElseOutTest() throws Exception {
        awaitOpenConnections(0);
        // Every connection there is, each begun on a query it never finishes, opened again as soon
        // as it's closed: a new client still gets in, and is answered.
        try (Closer hogs = Closer.create()) {
            for (int i = 0; i < MAX_CONNECTIONS; i++) {
                hogs.register(beginAQuery());
            }

            awaitOpenConnections(MAX_CONNECTIONS);
            for (int round = 0; round < 3; round++) {
                try (Socket client = connect()) {
                    hogs.register(beginAQuery());
                    assertEquals(ImmutableList.of("192.168.77.10"), ask(client, 120 + round, "foobar.home.foobar"));
                }
            }
        }
    }

    private Socket beginAQuery() throws IOException {
        final Socket socket = connect();
        final OutputStream out = socket.getOutputStream();
        out.write(new byte[] {0, 64, 0});
        out.flush();

        return socket;
    }

}
