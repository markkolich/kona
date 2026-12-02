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

package kona.engine.dns;

import com.google.common.net.InetAddresses;
import com.google.common.primitives.Bytes;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public final class ClientSubnetTest {

    private static final byte[] COOKIE = {0, 10, 0, 8, 1, 2, 3, 4, 5, 6, 7, 8};

    @Test
    public void readsAWholeIpv4Address() {
        assertEquals(InetAddresses.forString("192.168.2.2"), ClientSubnet.address(ecs(1, 32, 0, 192, 168, 2, 2)));
    }

    @Test
    public void readsAWholeIpv6Address() {
        final int[] option = new int[4 + 16];
        option[0] = 0;
        option[1] = 2;
        option[2] = 128;
        option[option.length - 1] = 1;
        assertEquals(InetAddresses.forString("::1"), ClientSubnet.address(option(option)));
    }

    @Test
    public void findsItAmongOtherOptions() {
        assertEquals(InetAddresses.forString("192.168.2.3"),
                ClientSubnet.address(Bytes.concat(COOKIE, ecs(1, 32, 0, 192, 168, 2, 3), COOKIE)));
    }

    /**
     * A shorter prefix names a network, not a device; a scope belongs in answers; two options are
     * ambiguous; and anything malformed is ignored.
     */
    @Test
    public void ignoresAnythingButOneWholeAddress() {
        assertNull(ClientSubnet.address(new byte[0]), "no options");
        assertNull(ClientSubnet.address(COOKIE), "no Client Subnet option");
        assertNull(ClientSubnet.address(ecs(1, 24, 0, 192, 168, 2)), "a /24");
        assertNull(ClientSubnet.address(ecs(1, 32, 24, 192, 168, 2, 2)), "a scope prefix in a query");
        assertNull(ClientSubnet.address(ecs(1, 32, 0, 192, 168, 2)), "too few address bytes");
        assertNull(ClientSubnet.address(ecs(3, 32, 0, 192, 168, 2, 2)), "an unknown family");
        assertNull(ClientSubnet.address(Bytes.concat(ecs(1, 32, 0, 192, 168, 2, 2), ecs(1, 32, 0, 192, 168, 2, 3))),
                "two of them");
        final byte[] truncated = ecs(1, 32, 0, 192, 168, 2, 2);
        assertNull(ClientSubnet.address(Arrays.copyOf(truncated, truncated.length - 1)), "truncated");
        assertNull(ClientSubnet.address(new byte[] {0, 8, 0}), "a truncated option header");
    }

    /**
     * A Client Subnet option: family, source prefix, scope prefix and address bytes.
     */
    private static byte[] ecs(
            final int family,
            final int sourcePrefix,
            final int scopePrefix,
            final int... address) {
        final int[] body = new int[4 + address.length];
        body[1] = family;
        body[2] = sourcePrefix;
        body[3] = scopePrefix;
        System.arraycopy(address, 0, body, 4, address.length);
        return option(body);
    }

    private static byte[] option(
            final int... body) {
        final byte[] option = new byte[4 + body.length];
        option[1] = (byte) ClientSubnet.OPTION_CODE;
        option[2] = (byte) (body.length >>> 8);
        option[3] = (byte) body.length;
        for (int i = 0; i < body.length; i++) {
            option[4 + i] = (byte) body[i];
        }
        return option;
    }

}
