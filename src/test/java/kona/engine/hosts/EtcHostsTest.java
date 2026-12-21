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

package kona.engine.hosts;

import com.google.common.collect.ImmutableList;
import com.google.common.net.InetAddresses;
import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class EtcHostsTest {

    @Test
    public void readsAHostsFileTest() throws Exception {
        final EtcHosts hosts = EtcHosts.load(Paths.get("src/test/resources/etc-hosts-test.txt"));
        final EtcHosts.Entry foobar = hosts.lookup("foobar.home.foobar").orElseThrow();
        assertEquals(ImmutableList.of(InetAddresses.forString("192.168.77.10")), foobar.addresses());
        assertFalse(foobar.isBlocked());
        assertTrue(hosts.lookup("foobar").isPresent(), "every name on the line");
        // Several lines for one name.
        final EtcHosts.Entry dual = hosts.lookup("dual.home.foobar").orElseThrow();
        assertEquals(ImmutableList.of(InetAddresses.forString("192.168.77.12")), dual.ipv4());
        assertEquals(ImmutableList.of(InetAddresses.forString("fd00::12")), dual.ipv6());
        // Lower cased, the trailing dot and the comment gone.
        assertTrue(hosts.lookup("printer.home.foobar").isPresent());
        assertTrue(hosts.lookup("good.example.org").isPresent(), "next to a bad name");
        assertTrue(hosts.lookup("ads.example.com").orElseThrow().isBlocked());
        assertTrue(hosts.lookup("ipv6-ads.example.com").orElseThrow().isBlocked());
        assertEquals(Optional.empty(), hosts.lookup("foobar.example.com"), "after an address that isn't one");

        final EtcHosts.Stats stats = hosts.stats();
        assertEquals(3, stats.blockedNames());
        assertEquals(2, stats.skippedLines(), "not-an-address, and 10.9.9.9 without a name");
        assertEquals(1, stats.skippedNames(), "bad_name!");
    }

    @Test
    public void answersReverseLookupsWithTheFirstNameTest() {
        final EtcHosts hosts = EtcHosts.parse("test", "127.0.0.1 localhost\n127.0.0.1 localhost.localdomain local\n"
                + "192.168.77.10 foobar.home.foobar foobar\n");
        assertEquals(Optional.of("localhost"), hosts.nameOf(InetAddresses.forString("127.0.0.1")));
        assertEquals(Optional.of("foobar.home.foobar"), hosts.nameOf(InetAddresses.forString("192.168.77.10")));
        assertEquals(Optional.empty(), hosts.nameOf(InetAddresses.forString("192.168.77.11")));
        assertEquals(3, hosts.stats().lines());
    }

    @Test
    public void sharesOneEntryAmongBlockedNamesTest() {
        final EtcHosts hosts = EtcHosts.parse("test", "0.0.0.0 a.example.com\n0.0.0.0 b.example.com\n");
        assertTrue(hosts.lookup("a.example.com").orElseThrow() == hosts.lookup("b.example.com").orElseThrow());
        assertEquals(2, hosts.stats().blockedNames());
    }

    @Test
    public void skipsZonedAndMalformedAddressesTest() {
        final EtcHosts hosts = EtcHosts.parse("test", "fe80::1%lo0 zoned\n1.2.3 short\n\t  \n# only a comment\n");
        assertEquals(0, hosts.stats().names());
        assertEquals(2, hosts.stats().skippedLines());
    }

}
