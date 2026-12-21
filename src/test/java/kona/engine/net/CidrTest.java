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

package kona.engine.net;

import com.google.common.net.InetAddresses;
import org.junit.jupiter.api.Test;

import java.net.Inet6Address;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class CidrTest {

    @Test
    public void matchesItsOwnFamilyTest() {
        final Cidr lan = Cidr.parse("192.168.0.0/16");
        assertTrue(lan.contains(InetAddresses.forString("192.168.77.10")));
        assertFalse(lan.contains(InetAddresses.forString("192.169.0.1")));
        assertFalse(lan.contains(InetAddresses.forString("fd00::1")));
        final Cidr ula = Cidr.parse("fc00::/7");
        assertTrue(ula.contains(InetAddresses.forString("fd00::12")));
        assertFalse(ula.contains(InetAddresses.forString("2001:db8::1")));
        assertEquals("172.16.0.0/12", Cidr.parse("172.20.1.1/12").toString(), "masked");
        assertTrue(Cidr.parse("10.0.0.1").contains(InetAddresses.forString("10.0.0.1")), "a host");
    }

    @Test
    public void treatsIpv4MappedAddressesAsIpv4Test() throws Exception {
        final byte[] mapped = new byte[16];
        mapped[10] = (byte) 0xFF;
        mapped[11] = (byte) 0xFF;
        mapped[12] = (byte) 192;
        mapped[13] = (byte) 168;
        mapped[14] = 77;
        mapped[15] = 10;
        assertTrue(Cidr.parse("192.168.0.0/16").contains(Inet6Address.getByAddress(null, mapped, -1)));
    }

    @Test
    public void refusesWhatIsntANetworkTest() {
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("example.com/8"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("10.0.0.0/x"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.of(new byte[5], 8));
        assertThrows(IllegalArgumentException.class, () -> Cidr.of(new byte[4], 33));
    }

    @Test
    public void makesANetworkFromBytesTest() {
        assertEquals(Cidr.parse("192.168.0.0/16"), Cidr.of(new byte[] {(byte) 192, (byte) 168, 77, 10}, 16), "masked");
        assertEquals(Cidr.parse("fd00::/8"), Cidr.of(InetAddresses.forString("fd00::12").getAddress(), 8));
    }

    @Test
    public void containsTheNetworksWhollyWithinItTest() {
        final Cidr lan = Cidr.parse("192.168.0.0/16");
        assertTrue(lan.contains(Cidr.parse("192.168.77.0/24")));
        assertTrue(lan.contains(Cidr.parse("192.168.77.10/32")));
        assertTrue(lan.contains(lan), "itself");
        assertFalse(lan.contains(Cidr.parse("192.0.0.0/8")), "only partly within");
        assertFalse(lan.contains(Cidr.parse("10.1.0.0/16")));
        assertFalse(Cidr.parse("fc00::/7").contains(lan), "the other family");
        assertTrue(Cidr.parse("fc00::/7").contains(Cidr.parse("fd00::/12")));
    }

}
