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

import com.google.common.collect.ImmutableList;
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.Test;

import java.io.DataOutputStream;
import java.net.Socket;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What arrives on port 53 is anyone's: garbage and answers (which would make Kona a reflector) are
 * dropped without a reply, other kinds of query are refused, and none of it stops the next query
 * being answered.
 */
public final class HardeningEndToEndTest extends AbstractEndToEndTest {

    public HardeningEndToEndTest() {
        super("kona-test.conf");
    }

    @Test
    public void dropsWhatIsntAQueryTest() throws Exception {
        assertFalse(udpAnswers(new byte[] {1, 2, 3}), "too short for a header");
        final byte[] answer = TestDns.query(1, "example.com", TestDns.A);
        answer[2] |= (byte) 0x80;
        assertFalse(udpAnswers(answer), "a response, not a query");
        final byte[] truncated = TestDns.query(2, "example.com", TestDns.A);

        assertFalse(udpAnswers(Arrays.copyOf(truncated, truncated.length - 3)), "a question cut short");
        // Still answering.
        final DnsResponse response = udp(TestDns.query(3, "foobar.home.foobar", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.168.77.10"), TestDns.answers(response));
        } finally {
            response.release();
        }

        final String diagnostics = getJson("/diagnostics").toString();
        assertTrue(diagnostics.contains("Not a query (dropped)"));
        assertTrue(diagnostics.contains("Failed on a bug (logged)"));
    }

    @Test
    public void refusesWhatItDoesntServeTest() throws Exception {
        expect(TestDns.NOTIMP, TestDns.queryWith(10, 2, 1, "example.com", TestDns.A, 1, null, false));
        expect(TestDns.FORMERR, TestDns.queryWith(11, 0, 2, "example.com", TestDns.A, 1, null, false));
        // CHAOS, as in version.bind.
        expect(TestDns.REFUSED, TestDns.queryWith(12, 0, 1, "version.bind", TestDns.TXT, 3, null, false));
        expect(TestDns.REFUSED, TestDns.query(13, "example.com", TestDns.AXFR));
        assertEquals("refused", lastQuery().path("outcome").asText());
        assertEquals(0L, upstream_.queries().size());
    }

    @Test
    public void closesTcpConnectionsThatSendGarbageTest() throws Exception {
        try (Socket socket = new Socket(dnsTcp_.getAddress(), dnsTcp_.getPort())) {
            socket.setSoTimeout(3_000);
            final DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeShort(5);
            out.write(new byte[] {9, 9, 9, 9, 9});
            out.flush();
            assertTrue(isClosed(socket), "closed without an answer");
        }

        // Still answering.
        final DnsResponse response = tcp(TestDns.query(20, "laptop", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.168.77.11"), TestDns.answers(response));
        } finally {
            response.release();
        }
    }

    private void expect(
            final int rcode,
            final byte[] query) throws Exception {
        final DnsResponse response = udp(query);
        try {
            assertEquals(rcode, response.code().intValue());
        } finally {
            response.release();
        }
    }

}
