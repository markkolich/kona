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
import kona.engine.net.Cidr;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class NamesTest {

    @Test
    public void normalizesAsKonaComparesTest() {
        assertEquals("www.example.com", Names.normalize("WWW.Example.COM."));
        assertEquals("", Names.normalize("."));
        assertEquals("WWW.Example.COM", Names.asAsked("WWW.Example.COM."));
    }

    @Test
    public void knowsPlainNamesAndDomainsTest() {
        assertTrue(Names.isPlain("printer"));
        assertFalse(Names.isPlain("printer.home.foobar"));
        assertFalse(Names.isPlain(""));
        assertTrue(Names.isWithin("nas.home.foobar", "home.foobar"));
        assertTrue(Names.isWithin("home.foobar", "home.foobar"));
        assertFalse(Names.isWithin("myhome.foobar", "home.foobar"));
        assertTrue(Names.isValid("_dns.resolver.arpa"));
        assertFalse(Names.isValid("bad..name"));
        assertFalse(Names.isValid("sp ace"));
    }

    @Test
    public void readsReverseLookupsTest() {
        assertEquals(Optional.of(InetAddresses.forString("192.168.77.10")),
                Names.reverseAddress("10.77.168.192.in-addr.arpa"));
        assertEquals(Optional.of(InetAddresses.forString("fd00::12")), Names.reverseAddress(
                "2.1.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.d.f.ip6.arpa"));
        assertEquals(Optional.empty(), Names.reverseAddress("168.192.in-addr.arpa"), "a whole network");
        assertEquals(Optional.empty(), Names.reverseAddress("300.77.168.192.in-addr.arpa"));
        assertEquals(Optional.empty(), Names.reverseAddress("www.example.com"));
        assertEquals("10.77.168.192.in-addr.arpa", Names.reverseName(InetAddresses.forString("192.168.77.10")));
        assertEquals(Optional.of(InetAddresses.forString("2001:db8::1")),
                Names.reverseAddress(Names.reverseName(InetAddresses.forString("2001:db8::1"))));
    }

    @Test
    public void readsTheNetworkAReverseNameIsAboutTest() {
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("192.168.77.0/24"), false)),
                Names.reverseNetwork("77.168.192.in-addr.arpa"));
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("192.168.77.10/32"), false)),
                Names.reverseNetwork("10.77.168.192.in-addr.arpa"), "an address");
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("10.0.0.0/8"), false)),
                Names.reverseNetwork("10.in-addr.arpa"));
        // DNS-SD's browse-domain questions: labels in front, then the interface's network.
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("192.168.77.0/32"), true)),
                Names.reverseNetwork("lb._dns-sd._udp.0.77.168.192.in-addr.arpa"));
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("10.1.195.208/32"), true)),
                Names.reverseNetwork("lb._dns-sd._udp.208.195.1.10.in-addr.arpa"));
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("4.3.2.1/32"), true)),
                Names.reverseNetwork("9.1.2.3.4.in-addr.arpa"), "at most four octets");
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("168.0.0.0/8"), true)),
                Names.reverseNetwork("300.168.in-addr.arpa"), "up to the first label that isn't an octet");
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("fd00::/8"), false)),
                Names.reverseNetwork("d.f.ip6.arpa"));
        assertEquals(Optional.of(new Names.ReverseNetwork(Cidr.parse("fd00::/12"), true)),
                Names.reverseNetwork("b._dns-sd._udp.0.d.F.ip6.arpa"));
        assertEquals(Optional.empty(), Names.reverseNetwork("_dns-sd._udp.in-addr.arpa"), "no address labels");
        assertEquals(Optional.empty(), Names.reverseNetwork("in-addr.arpa"));
        assertEquals(Optional.empty(), Names.reverseNetwork("www.example.com"));
    }

}
