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

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Sets;
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What Kona answers itself, as dnsmasq did: names in the hosts file (and blocked ones), reverse
 * lookups of its addresses, and the names that never leave the house. None of it goes upstream.
 */
public final class HostsEndToEndTest extends AbstractEndToEndTest {

    public HostsEndToEndTest() {
        super("kona-test.conf");
    }

    @Test
    public void answersNamesInTheHostsFileTest() throws Exception {
        final DnsResponse response = udp(TestDns.query(0x1234, "foobar.home.foobar", TestDns.A));
        try {
            assertEquals(0x1234, response.id());
            assertEquals(TestDns.NOERROR, response.code().intValue());
            assertTrue(response.isAuthoritativeAnswer(), "aa, as dnsmasq sets for the hosts file");
            assertTrue(response.isRecursionAvailable());
            assertEquals(ImmutableList.of("192.168.77.10"), TestDns.answers(response));
            assertEquals(7200L, TestDns.answer(response, 0).timeToLive(), "hosts.ttl, dnsmasq's local-ttl");
        } finally {
            response.release();
        }

        // The short name on the same line too, and over TCP.
        final DnsResponse tcp = tcp(TestDns.query(2, "foobar", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.168.77.10"), TestDns.answers(tcp));
        } finally {
            tcp.release();
        }

        assertEquals(0L, upstream_.queries().size());
    }

    /**
     * A burst from one socket, which under epoll arrives in a few recvmmsg calls and is answered in
     * a few sendmmsg calls: every query answered, each with its own ID.
     */
    @Test
    public void answersABurstOfQueriesTest() throws Exception {
        final int burst = 200;
        final Set<Integer> ids = Sets.newHashSet();
        try (DatagramSocket socket = TestDns.loopbackSocket()) {
            socket.setReceiveBufferSize(1024 * 1024);
            socket.setSoTimeout(3_000);
            for (int id = 0; id < burst; id++) {
                final byte[] query = TestDns.query(id, id % 2 == 0 ? "foobar" : "ads.example.com", TestDns.A);
                socket.send(new DatagramPacket(query, query.length, dnsUdp_));
            }

            for (int i = 0; i < burst; i++) {
                final DatagramPacket packet = new DatagramPacket(new byte[512], 512);
                socket.receive(packet);
                ids.add(TestDns.id(packet.getData()));
            }
        }

        assertEquals(burst, ids.size());
    }

    @Test
    public void answersInTheCaseAskedTest() throws Exception {
        final DnsResponse response = udp(TestDns.query(3, "PRINTER.home.FOOBAR", TestDns.A));
        try {
            assertEquals("PRINTER.home.FOOBAR", TestDns.questionName(response));
            assertEquals("PRINTER.home.FOOBAR.", TestDns.answer(response, 0).name());
            assertEquals(ImmutableList.of("192.168.77.13"), TestDns.answers(response));
        } finally {
            response.release();
        }
    }

    @Test
    public void answersOtherTypesWithNoRecordsRatherThanAskingUpstreamTest() throws Exception {
        for (final int type : new int[] {TestDns.AAAA, TestDns.MX, TestDns.HTTPS, TestDns.TXT}) {
            final DnsResponse response = udp(TestDns.query(4, "laptop.home.foobar", type));
            try {
                assertEquals(TestDns.NOERROR, response.code().intValue(), "NODATA, not NXDOMAIN: the name exists");
                assertEquals(ImmutableList.of(), TestDns.answers(response));
            } finally {
                response.release();
            }
        }

        final DnsResponse dual = udp(TestDns.query(5, "dual.home.foobar", TestDns.AAAA));
        try {
            assertEquals(ImmutableList.of("fd00::12"), TestDns.answers(dual));
        } finally {
            dual.release();
        }

        assertEquals(0L, upstream_.queries().size());
    }

    @Test
    public void blocksNamesPointedAtNowhereTest() throws Exception {
        final DnsResponse a = udp(TestDns.query(6, "ads.example.com", TestDns.A));
        final DnsResponse aaaa = udp(TestDns.query(7, "ads.example.com", TestDns.AAAA));
        final DnsResponse v6 = udp(TestDns.query(8, "ipv6-ads.example.com", TestDns.AAAA));
        try {
            assertEquals(ImmutableList.of("0.0.0.0"), TestDns.answers(a));
            // Unlike dnsmasq 2.80, which sent these upstream: a blocked name never leaves the house.
            assertEquals(ImmutableList.of(), TestDns.answers(aaaa));
            assertEquals(ImmutableList.of("::"), TestDns.answers(v6));
        } finally {
            a.release();
            aaaa.release();
            v6.release();
        }

        assertEquals(0L, upstream_.queries().size());
        assertEquals("blocked", lastQuery().path("outcome").asText());
    }

    @Test
    public void answersReverseLookupsOfItsAddressesTest() throws Exception {
        final DnsResponse ptr = udp(TestDns.query(9, "10.77.168.192.in-addr.arpa", TestDns.PTR));
        final DnsResponse v6 = udp(TestDns.query(10,
                "2.1.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.d.f.ip6.arpa", TestDns.PTR));
        try {
            assertEquals(ImmutableList.of("PTR foobar.home.foobar."), TestDns.answers(ptr), "the first name");
            assertEquals(ImmutableList.of("PTR dual.home.foobar."), TestDns.answers(v6));
        } finally {
            ptr.release();
            v6.release();
        }
    }

    @Test
    public void keepsLocalNamesFromUpstreamTest() throws Exception {
        for (final String name : ImmutableList.of(
                // dnsmasq's local=/home.foobar/
                "nothere.home.foobar",
                // domain-needed
                "printer",
                // bogus-priv
                "99.77.168.192.in-addr.arpa", "5.0.0.10.in-addr.arpa", "1.0.16.172.in-addr.arpa",
                // ... and names under a private network's reverse name, as DNS-SD asks for each
                // interface's network (RFC 6763 section 11), a VPN's /32 included
                "lb._dns-sd._udp.0.77.168.192.in-addr.arpa", "b._dns-sd._udp.208.195.1.10.in-addr.arpa",
                "lb._dns-sd._udp.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.d.f.ip6.arpa",
                // ... and a private network's own name, with no hosts-file address in it
                "16.172.in-addr.arpa",
                // reserved-domains, by default: set aside for local use, or what routers use
                "printer.local", "nas.lan", "foobar.home.arpa", "foobar.internal", "foobar.localhost",
                "_dns.resolver.arpa", "foobar.localdomain", "foobar.home", "foobar.corp", "foobar.test")) {
            final DnsResponse response = udp(TestDns.query(11, name, name.endsWith("arpa") ? TestDns.PTR : TestDns.A));
            try {
                assertEquals(TestDns.NXDOMAIN, response.code().intValue(), name);
            } finally {
                response.release();
            }

            assertEquals("local", lastQuery().path("outcome").asText(), name);
        }

        assertEquals(0L, upstream_.queries().size());
        // The hosts file still answers first.
        final DnsResponse localhost = udp(TestDns.query(13, "localhost", TestDns.A));
        try {
            assertEquals(ImmutableList.of("127.0.0.1"), TestDns.answers(localhost));
        } finally {
            localhost.release();
        }

        // A public address's reverse lookup does go upstream, and so do names under a public
        // network's, and a network with public addresses in it.
        for (final String name : ImmutableList.of("8.8.8.8.in-addr.arpa", "lb._dns-sd._udp.0.0.51.198.in-addr.arpa",
                "192.in-addr.arpa")) {
            udp(TestDns.query(12, name, TestDns.PTR)).release();
            assertEquals(1L, upstream_.count(name), name);
        }
    }

    /**
     * A private network the hosts file has addresses in exists in the reverse tree, so its name
     * gets "no records" rather than "not found", which a client that caches "not found" for the
     * names under it (RFC 8020) would take to mean those addresses have no names either.
     */
    @Test
    public void answersAPrivateNetworkWithHostsFileAddressesWithNoRecordsTest() throws Exception {
        for (final String name : ImmutableList.of("77.168.192.in-addr.arpa", "168.192.in-addr.arpa")) {
            final DnsResponse response = udp(TestDns.query(14, name, TestDns.PTR));
            try {
                assertEquals(TestDns.NOERROR, response.code().intValue(), name);
                assertEquals(ImmutableList.of(), TestDns.answers(response), name);
            } finally {
                response.release();
            }

            assertEquals("local", lastQuery().path("outcome").asText(), name);
        }

        // A hosts-file address's own name has a PTR record and nothing else.
        final DnsResponse a = udp(TestDns.query(15, "10.77.168.192.in-addr.arpa", TestDns.A));
        try {
            assertEquals(TestDns.NOERROR, a.code().intValue());
            assertEquals(ImmutableList.of(), TestDns.answers(a));
        } finally {
            a.release();
        }

        assertEquals("hosts", lastQuery().path("outcome").asText());
        assertEquals(0L, upstream_.queries().size());
    }

    @Test
    public void readsTheHostsFileAgainWhenItChangesTest() throws Exception {
        final DnsResponse before = udp(TestDns.query(13, "new.home.foobar", TestDns.A));
        try {
            assertEquals(TestDns.NXDOMAIN, before.code().intValue());
        } finally {
            before.release();
        }

        // An address no other test asks about: the tests share one server and hosts file, in no
        // set order, and 192.168.77.99 must stay "not found" for keepsLocalNamesFromUpstreamTest.
        Files.writeString(hostsFile_, "\n192.168.77.98 new.home.foobar\n", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);
        boolean found = false;
        for (int i = 0; i < 50 && !found; i++) {
            Thread.sleep(100L);
            final DnsResponse after = udp(TestDns.query(14, "new.home.foobar", TestDns.A));
            try {
                found = TestDns.answers(after).equals(ImmutableList.of("192.168.77.98"));
            } finally {
                after.release();
            }
        }

        assertTrue(found, "read within 5 s");
        assertFalse(getJson("/hosts").path("rows").isEmpty());
    }

}
