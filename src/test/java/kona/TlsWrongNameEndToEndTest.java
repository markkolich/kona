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
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A server whose certificate is for another name than {@code kona.upstream.tls-name} gets no
 * question: whoever it is, it isn't the server meant (an interception, say).
 */
public final class TlsWrongNameEndToEndTest extends AbstractEndToEndTest {

    public TlsWrongNameEndToEndTest() {
        super("kona-test.conf");
    }

    @Override
    protected SSLContext upstreamTls() throws Exception {
        return FakeUpstream.tls("upstream-tls.p12");
    }

    @Override
    protected Map<String, String> systemProperties() {
        return TlsForwardingEndToEndTest.tlsProperties("other.foobar");
    }

    /**
     * Each question tries to connect afresh, and each attempt fails: nothing is remembered.
     */
    @Test
    public void refusesACertificateForAnotherNameTest() throws Exception {
        for (int i = 0; i < 2; i++) {
            final DnsResponse response = udp(TestDns.query(9, "refused-" + i + ".example.com", TestDns.A));
            try {
                assertEquals(TestDns.SERVFAIL, response.code().intValue());
            } finally {
                response.release();
            }
        }

        assertTrue(upstream_.queries().isEmpty(), "no question went to it");
        final JsonNode upstream = getJson("/diagnostics").path("upstreams").get(0);
        assertTrue(upstream.path("connections").asText().startsWith("0 "), upstream.path("connections").asText());
        assertFalse(upstream.path("connections").asText().endsWith("(0 failed)"), "each attempt failed");
    }

}
