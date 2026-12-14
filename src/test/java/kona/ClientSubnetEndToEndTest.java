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
import com.google.common.collect.ImmutableMap;
import com.google.common.primitives.Bytes;
import io.netty.handler.codec.dns.DnsResponse;
import kona.engine.dns.ClientSubnet;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Queries from a trusted forwarder (here, the test itself on loopback) are counted as from the
 * device its EDNS Client Subnet option names, as a VPN server's devices can be: in the query
 * log, with the device's name from the hosts file, and on the Clients tab. Answers still come back
 * to the forwarder.
 */
public final class ClientSubnetEndToEndTest extends AbstractEndToEndTest {

    public ClientSubnetEndToEndTest() {
        super("kona-test.conf");
    }

    @Override
    protected Map<String, String> systemProperties() {
        return ImmutableMap.of("kona.dns.client-subnet-from.0", "127.0.0.0/8");
    }

    @Test
    public void countsQueriesAsFromTheClientTheForwarderNamesTest() throws Exception {
        // 192.168.77.11 is "laptop" in the test hosts file.
        final DnsResponse response = udp(withClientSubnet(TestDns.ednsQuery(1, "foobar.home.foobar", TestDns.A, 512,
                false), 192, 168, 77, 11));
        try {
            assertEquals("192.168.77.10", TestDns.answers(response).get(0), "answered, back to the forwarder");
        } finally {
            response.release();
        }

        final JsonNode query = lastQuery();
        assertEquals("192.168.77.11", query.path("client").asText());
        assertEquals("laptop", query.path("clientName").asText());

        boolean listed = false;
        for (final JsonNode client : getJson("/clients").path("clients")) {
            listed |= "192.168.77.11".equals(client.path("address").asText());
        }

        assertTrue(listed, "on the Clients tab");
    }

    @Test
    public void countsQueriesWithoutTheOptionAsTheForwardersTest() throws Exception {
        udp(TestDns.ednsQuery(2, "foobar.home.foobar", TestDns.A, 512, false)).release();
        assertEquals("127.0.0.1", lastQuery().path("client").asText());
    }

    @Test
    public void ignoresAPrefixShorterThanAWholeAddressTest() throws Exception {
        udp(withClientSubnet(TestDns.ednsQuery(3, "foobar.home.foobar", TestDns.A, 512, false), 192, 168, 77))
                .release();
        assertFalse("192.168.77.0".equals(lastQuery().path("client").asText()));
        assertEquals("127.0.0.1", lastQuery().path("client").asText());
    }

    /**
     * {@code query}, which must end with an empty OPT record, with a Client Subnet option for
     * {@code address} (4 bytes: a /32; fewer: that many bytes' prefix) in it.
     */
    private static byte[] withClientSubnet(
            final byte[] query,
            final int... address) {
        final byte[] option = new byte[4 + 4 + address.length];
        option[1] = (byte) ClientSubnet.OPTION_CODE;
        option[3] = (byte) (4 + address.length);
        option[5] = 1;
        option[6] = (byte) (address.length * 8);
        for (int i = 0; i < address.length; i++) {
            option[8 + i] = (byte) address[i];
        }

        final byte[] tagged = Bytes.concat(query, option);
        tagged[query.length - 2] = (byte) (option.length >>> 8);
        tagged[query.length - 1] = (byte) option.length;

        return tagged;
    }

}
