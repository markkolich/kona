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

import com.fasterxml.jackson.databind.JsonNode;
import io.netty.handler.codec.dns.DnsResponse;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * What the TCP listener's tests share: connections of their own to it, queries and answers on them
 * framed as RFC 1035 4.2.2 has it, and the diagnostics page's count of connections.
 */
public abstract class AbstractTcpEndToEndTest extends AbstractEndToEndTest {

    // Longer than the tests' idle timeouts, so closing is the server's doing and not a read timing out.
    protected static final int READ_TIMEOUT_MILLIS = 5_000;

    private static final long AWAIT_MILLIS = 3_000L;
    private static final int STILL_OPEN_MILLIS = 300;

    protected AbstractTcpEndToEndTest(
            final String config) {
        super(config);
    }

    protected Socket connect() throws IOException {
        final Socket socket = new Socket(dnsTcp_.getAddress(), dnsTcp_.getPort());
        socket.setSoTimeout(READ_TIMEOUT_MILLIS);

        return socket;
    }

    protected static void send(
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
    protected static DnsResponse receive(
            final Socket socket) throws IOException {
        final DataInputStream in = new DataInputStream(socket.getInputStream());
        final byte[] answer = new byte[in.readUnsignedShort()];
        in.readFully(answer);

        return TestDns.decode(answer);
    }

    /**
     * Asks for {@code name}'s A records on {@code socket} and returns the answer's addresses.
     */
    protected static List<String> ask(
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
    protected static boolean isClosedWithin(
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
     * The TCP connections open now, refused since startup and closed to make room since startup,
     * from the diagnostics page's "TCP connections" row ("3 open, 1 refused, 2 closed to make room").
     */
    protected long[] connections() throws Exception {
        for (final JsonNode row : getJson("/diagnostics").path("server")) {
            if ("TCP connections".equals(text(row, "label"))) {
                final String[] words = row.path("value").asText().replace(",", "").split(" ");
                return new long[] {Long.parseLong(words[0]), Long.parseLong(words[2]), Long.parseLong(words[4])};
            }
        }

        throw new AssertionError("no TCP connections row on the diagnostics page");
    }

    /**
     * Waits for the server to see connections the client closed (or it closed) as closed.
     */
    protected void awaitOpenConnections(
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
