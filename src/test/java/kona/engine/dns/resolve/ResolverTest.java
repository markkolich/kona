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

package kona.engine.dns.resolve;

import kona.TestDns;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.RateMeter;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The resolver's decisions before anything is asked of upstream, without sockets: the hosts file
 * and the rules, the allow list, who a query is from, and what's counted.
 */
public final class ResolverTest extends AbstractResolverTest {

    @Test
    public void answersFromTheHostsFileFirstTest() {
        final Captured reply = resolve(request(1, "Foobar.home.foobar", TestDns.A));
        assertEquals(TestDns.NOERROR, reply.getAnswer().rcode());
        assertTrue(reply.getAnswer().authoritative());
        assertEquals("192.168.77.10", reply.getAnswer().records().get(0).address().getHostAddress());
        assertEquals(7200L, reply.getAnswer().records().get(0).ttl());
        assertEquals(Outcome.HOSTS, lastOutcome());
        assertEquals(Outcome.BLOCKED, resolver_.local("ads.example.com", TestDns.AAAA).orElseThrow().outcome());
        assertTrue(asked_.isEmpty());
    }

    @Test
    public void keepsEachAllowedClientsHistoryButNoOneElsesTest() {
        resolve(request(1, "foobar.home.foobar", TestDns.A));
        resolve(new Request(new InetSocketAddress("203.0.113.9", 5353), Request.Transport.UDP, 2, 0, 1,
                "foobar.home.foobar", TestDns.A, 1, true, 0, null, System.nanoTime()));
        assertEquals(1, clients_.size(), "not the client outside the allowed networks");
        assertEquals(1L, clients_.snapshot(0L, "192.168.77.50").orElseThrow().here());
    }

    /**
     * A VPN server sends every device's DNS from its own address, naming the device in an EDNS
     * Client Subnet option: from a forwarder in client-subnet-from, the query counts as that
     * device's, in the query log and the clients' history.
     */
    @Test
    public void countsATrustedForwardersQueriesAsTheClientItNamesTest() {
        final Captured reply = resolve(fromSubnet(FORWARDER, "10.77.0.2"));
        assertNotNull(reply.getAnswer(), "answered, back to the forwarder");
        assertEquals("10.77.0.2", lastEvent().client());
        assertEquals(1L, clients_.snapshot(0L, "10.77.0.2").orElseThrow().here());
        assertTrue(clients_.snapshot(0L, "192.168.77.10").isEmpty(), "not the forwarder itself");
    }

    @Test
    public void ignoresAClientSubnetFromAnyoneElseTest() {
        resolve(fromSubnet(LAN_CLIENT, "10.77.0.2"));
        assertEquals("192.168.77.50", lastEvent().client(), "a LAN device can't pass for another");
        assertTrue(clients_.snapshot(0L, "10.77.0.2").isEmpty());
    }

    @Test
    public void clientSubnetDoesntGetAnOutsiderAnsweredTest() {
        final Captured reply = resolve(fromSubnet(new InetSocketAddress("203.0.113.9", 5353), "192.168.77.50"));
        assertNull(reply.getAnswer(), "the allow list is checked against where the query came from");
        assertNull(reply.getRelayed());
        assertEquals("203.0.113.9", lastEvent().client());
    }

    @Test
    public void ignoresClientsOutsideTheAllowedNetworksTest() {
        final Captured reply = new Captured();
        resolver_.resolve(new Request(new InetSocketAddress("203.0.113.9", 5353), Request.Transport.UDP, 1, 0, 1,
                "example.com", TestDns.A, 1, true, 0, null, System.nanoTime()), reply);
        assertNull(reply.getAnswer());
        assertNull(reply.getRelayed());
        assertEquals(Outcome.REFUSED, lastOutcome());
        assertTrue(asked_.isEmpty());
    }

    /**
     * bogus-priv keeps the whole of a private range's reverse tree here, as RFC 6303 has it: not
     * only an address's own name, but DNS-SD's questions under a network's.
     */
    @Test
    public void keepsPrivateReverseNamesHereTest() {
        final Resolver.Local dnsSd =
                resolver_.local("lb._dns-sd._udp.208.195.1.10.in-addr.arpa", TestDns.PTR).orElseThrow();
        assertEquals(Outcome.LOCAL, dnsSd.outcome());
        assertEquals(TestDns.NXDOMAIN, dnsSd.answer().rcode());
        assertEquals(TestDns.NXDOMAIN,
                resolver_.local("5.0.0.10.in-addr.arpa", TestDns.PTR).orElseThrow().answer().rcode());
        // The LAN's network has the hosts file's addresses in it: it exists, with no records.
        final Resolver.Local lan = resolver_.local("77.168.192.in-addr.arpa", TestDns.PTR).orElseThrow();
        assertEquals(TestDns.NOERROR, lan.answer().rcode());
        assertTrue(lan.answer().records().isEmpty());
        // Public networks' names go upstream.
        assertTrue(resolver_.local("lb._dns-sd._udp.0.0.51.198.in-addr.arpa", TestDns.PTR).isEmpty());
        assertTrue(resolver_.local("192.in-addr.arpa", TestDns.PTR).isEmpty());
    }

    @Test
    public void previewsWithoutCountingTest() {
        assertEquals(Outcome.HOSTS, resolver_.preview("foobar", TestDns.A).outcome());
        assertEquals(Outcome.LOCAL, resolver_.preview("printer", TestDns.A).outcome(), "domain-needed");
        assertEquals(Outcome.FORWARDED, resolver_.preview("example.com", TestDns.A).outcome());
        assertEquals(0L, resolver_.counters().queries());
        assertTrue(asked_.isEmpty());
    }

    @Test
    public void countsQueriesAnsweredFromTheCacheByUpstreamAndFromTheHostsFileTest() throws Exception {
        resolve(request(1, "counted.example.com", TestDns.A));
        asked_.get(0).callback().answered(upstreamAnswer("counted.example.com", "192.0.2.70"), UPSTREAM);
        resolve(request(2, "counted.example.com", TestDns.A));
        resolve(request(3, "counted.example.com", TestDns.A));
        resolve(request(4, "foobar.home.foobar", TestDns.A));
        // Blocked in the hosts file: none of them.
        resolve(request(5, "ads.example.com", TestDns.A));
        final RateMeter.Day day = rate_.day(now_);
        assertEquals(2L, day.fromCache().get(RateMeter.DAY_MINUTES - 1));
        assertEquals(1L, day.fromUpstream().get(RateMeter.DAY_MINUTES - 1));
        assertEquals(1L, day.fromHosts().get(RateMeter.DAY_MINUTES - 1));
    }

}
