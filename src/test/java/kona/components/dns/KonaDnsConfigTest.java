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

package kona.components.dns;

import com.google.common.collect.ImmutableList;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import kona.exceptions.KonaException;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class KonaDnsConfigTest {

    @Test
    public void readsTheDefaultsTest() {
        final KonaDnsConfig config = config("");
        assertEquals(new InetSocketAddress("127.0.0.1", 1053), config.getBind());
        assertEquals(ImmutableList.of(new InetSocketAddress("1.1.1.1", 53), new InetSocketAddress("1.0.0.1", 53)),
                config.getUpstreams(), "port 53 unless given");
        assertEquals(1000, config.getCacheSize());
    }

    @Test
    public void asksOverTlsOnPort853WithATlsNameTest() {
        assertTrue(config("").getUpstreamTlsName().isEmpty(), "plain DNS by default");
        final KonaDnsConfig config = config("kona.upstream.servers = [\"192.0.2.53\", \"192.0.2.54:8853\"]\n"
                + "kona.upstream.tls-name = \" ABC123.dns.example.com \"");
        assertEquals(Optional.of("abc123.dns.example.com"), config.getUpstreamTlsName());
        assertEquals(ImmutableList.of(new InetSocketAddress("192.0.2.53", 853), new InetSocketAddress("192.0.2.54",
                8853)), config.getUpstreams(), "port 853 unless given");
        for (final String bad : ImmutableList.of("192.0.2.53", "dns.example.com.", "dns..example.com", "localhost",
                "dns example.com")) {
            assertThrows(KonaException.class, () -> config("kona.upstream.tls-name = \"" + bad + "\""), bad);
        }
    }

    @Test
    public void refusesToForwardToItselfTest() {
        assertThrows(KonaException.class, () -> config("kona.dns.bind = \"0.0.0.0:53\"\n"
                + "kona.upstream.servers = [\"127.0.0.1\"]"));
        assertThrows(KonaException.class, () -> config("kona.dns.bind = \"192.168.77.10:53\"\n"
                + "kona.upstream.servers = [\"192.168.77.10:53\"]"));
        // Another port on loopback is someone else.
        assertEquals(5353, config("kona.dns.bind = \"0.0.0.0:53\"\n"
                + "kona.upstream.servers = [\"127.0.0.1:5353\"]").getUpstreams().get(0).getPort());
    }

    @Test
    public void refusesNamesAndNonsenseTest() {
        assertThrows(KonaException.class, () -> config("kona.upstream.servers = [\"dns.example.com\"]"));
        assertThrows(KonaException.class, () -> config("kona.upstream.servers = []"));
        assertThrows(KonaException.class, () -> config("kona.dns.bind = \"127.0.0.1\""), "needs a port");
        assertThrows(KonaException.class, () -> config("kona.dns.allow = [\"lan\"]"));
        assertThrows(KonaException.class, () -> config("kona.dns.transport = \"kqueue\""));
        assertThrows(KonaException.class, () -> config("kona.cache.min-ttl = 2d"), "above max-ttl");
    }

    @Test
    public void keepsEachClientsShareWithinTheLimitTest() {
        final KonaDnsConfig defaults = config("");
        assertEquals(64, defaults.getUpstreamMaxPendingPerClient());
        assertEquals(8, defaults.getTcpMaxConnectionsPerClient());
        assertThrows(KonaException.class, () -> config("kona.upstream.max-pending-per-client = 0"));
        assertThrows(KonaException.class, () -> config("kona.upstream.max-pending = 32"), "64 is more than 32");
        assertThrows(KonaException.class, () -> config("kona.dns.tcp.max-connections-per-client = 65"));
        assertEquals(4, config("kona.dns.tcp.max-connections = 4\nkona.dns.tcp.max-connections-per-client = 4")
                .getTcpMaxConnectionsPerClient());
    }

    @Test
    public void keepsReservedDomainsHereUnlessToldNotToTest() {
        final List<String> reserved = config("").getRules().reservedDomains();
        assertTrue(reserved.containsAll(ImmutableList.of("local", "lan", "home.arpa", "internal", "resolver.arpa")),
                reserved.toString());
        assertEquals("lan", config("kona.rules.local-domains = [\"foobar.local\"]").getRules()
                .localDomainOf("nas.lan"), "local-domains adds to them, not replaces them");
        assertNull(config("kona.rules.reserved-domains = []").getRules().localDomainOf("nas.lan"));
    }

    @Test
    public void normalizesDomainsTest() {
        assertEquals(ImmutableList.of("home.foobar"),
                config("kona.rules.local-domains = [\".Home.Foobar.\"]").getRules().localDomains());
    }

    private static KonaDnsConfig config(
            final String overrides) {
        final Config config = ConfigFactory.parseString(overrides)
                .withFallback(ConfigFactory.parseResources("application.conf"))
                .resolve()
                .getConfig("kona");
        return new KonaDnsConfig(config);
    }

}
