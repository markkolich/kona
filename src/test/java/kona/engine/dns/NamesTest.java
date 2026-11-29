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
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class NamesTest {

    @Test
    public void normalizesAsKonaCompares() {
        assertEquals("www.example.com", Names.normalize("WWW.Example.COM."));
        assertEquals("", Names.normalize("."));
        assertEquals("WWW.Example.COM", Names.asAsked("WWW.Example.COM."));
    }

    @Test
    public void knowsPlainNamesAndDomains() {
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
    public void readsReverseLookups() {
        assertEquals(Optional.of(InetAddresses.forString("192.168.1.10")),
                Names.reverseAddress("10.1.168.192.in-addr.arpa"));
        assertEquals(Optional.of(InetAddresses.forString("fd00::12")), Names.reverseAddress(
                "2.1.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.d.f.ip6.arpa"));
        assertEquals(Optional.empty(), Names.reverseAddress("168.192.in-addr.arpa"), "a whole network");
        assertEquals(Optional.empty(), Names.reverseAddress("300.1.168.192.in-addr.arpa"));
        assertEquals(Optional.empty(), Names.reverseAddress("www.example.com"));
        assertEquals("10.1.168.192.in-addr.arpa", Names.reverseName(InetAddresses.forString("192.168.1.10")));
        assertEquals(Optional.of(InetAddresses.forString("2001:db8::1")),
                Names.reverseAddress(Names.reverseName(InetAddresses.forString("2001:db8::1"))));
    }

}
