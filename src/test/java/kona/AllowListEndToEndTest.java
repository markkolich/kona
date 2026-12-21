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

import org.junit.jupiter.api.Test;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Queries from networks outside {@code kona.dns.allow} get no answer at all, as dnsmasq's
 * local-service ignores them, so Kona can't be used against someone else. The tests ask from
 * loopback, which {@code kona-acl-test.conf} leaves out.
 */
public final class AllowListEndToEndTest extends AbstractEndToEndTest {

    public AllowListEndToEndTest() {
        super("kona-acl-test.conf");
    }

    @Test
    public void ignoresQueriesFromOtherNetworksTest() throws Exception {
        assertFalse(udpAnswers(TestDns.query(1, "foobar.home.foobar", TestDns.A)));
        assertFalse(udpAnswers(TestDns.query(2, "example.com", TestDns.A)));
        assertEquals(0L, upstream_.queries().size());
        assertEquals("refused", lastQuery().path("outcome").asText());
        assertEquals("not from an allowed network", lastQuery().path("detail").asText());
    }

    @Test
    public void closesTcpConnectionsFromOtherNetworksTest() throws Exception {
        try (Socket socket = new Socket(dnsTcp_.getAddress(), dnsTcp_.getPort())) {
            socket.setSoTimeout(3_000);
            final byte[] query = TestDns.query(3, "foobar.home.foobar", TestDns.A);
            final DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            try {
                out.writeShort(query.length);
                out.write(query);
                out.flush();
            } catch (final IOException e) {
                // Already closed.
            }

            assertTrue(isClosed(socket), "closed without an answer");
        }
    }

}
