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

package kona.engine.dns.resolve;

import com.google.common.collect.ImmutableList;
import kona.engine.dns.Names;
import kona.engine.net.Cidr;

import java.net.InetAddress;
import java.util.List;
import java.util.stream.Stream;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * What Kona answers without asking upstream, and which upstream answers it won't pass on: the
 * dnsmasq options the Pi ran with, by the same names.
 *
 * <p>{@code domainNeeded}: never send a plain name ("printer", without dots) upstream: dnsmasq's
 * domain-needed. {@code bogusPriv}: never send a reverse lookup of a private address upstream, nor
 * any other name in a private range's reverse tree (RFC 6303): dnsmasq's bogus-priv, and more.
 * {@code localDomains}: domains answered only from the hosts file, e.g. "foobar.local": dnsmasq's
 * local=/foobar.local/. {@code reservedDomains}: more domains answered only from the hosts file:
 * the ones set aside for local use (local, home.arpa, internal, ...) and those routers use (lan,
 * home, ...), which no public resolver has anything for, so asking one only tells it what's on the
 * LAN. {@code rebindProtection}: drop upstream answers that point a name at a private address:
 * dnsmasq's stop-dns-rebind. {@code rebindLocalhostOk}: let upstream answers point at 127.0.0.0/8
 * and ::1: dnsmasq's rebind-localhost-ok. {@code rebindOkDomains}: domains whose names may point at
 * private addresses: dnsmasq's rebind-domain-ok.
 */
public record Rules(
        boolean domainNeeded,
        boolean bogusPriv,
        List<String> localDomains,
        List<String> reservedDomains,
        boolean rebindProtection,
        boolean rebindLocalhostOk,
        List<String> rebindOkDomains) {

    /**
     * Private and other non-public ranges no reverse lookup is sent upstream for: RFC 1918, shared
     * address space (carrier NAT, Tailscale), loopback, link-local, "this network", and IPv6's
     * unique local, link-local, loopback and unspecified addresses.
     */
    private static final List<Cidr> PRIVATE = cidrs("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
            "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "0.0.0.0/8", "fc00::/7", "fe80::/10", "::1/128",
            "::/128");

    private static final List<Cidr> LOOPBACK = cidrs("127.0.0.0/8", "::1/128");

    public Rules {
        checkNotNull(localDomains, "Local domains cannot be null.");
        checkNotNull(reservedDomains, "Reserved domains cannot be null.");
        checkNotNull(rebindOkDomains, "Rebind ok domains cannot be null.");
    }

    /**
     * Whether a reverse lookup of {@code address} stays here: it's in a private range.
     */
    public static boolean isPrivate(
            final InetAddress address) {
        return PRIVATE.stream().anyMatch(cidr -> cidr.contains(address));
    }

    /**
     * Whether a reverse-tree name about {@code network} stays here: all of the network is in a
     * private range. That covers a private network's own name, such as 168.192.in-addr.arpa, and
     * every name under it - RFC 6303's locally served zones - but not 192.in-addr.arpa, which
     * has public addresses in it too.
     */
    public static boolean isPrivate(
            final Cidr network) {
        return PRIVATE.stream().anyMatch(cidr -> cidr.contains(network));
    }

    /**
     * Whether {@code address} in an upstream answer for {@code name} is a rebinding attempt: a
     * private address, for a name that isn't in a rebind-ok domain.
     */
    public boolean isRebind(
            final String name,
            final InetAddress address) {
        if (!rebindProtection || rebindOkDomains.stream().anyMatch(d -> Names.isWithin(name, d))) {
            return false;
        }

        if (rebindLocalhostOk && LOOPBACK.stream().anyMatch(cidr -> cidr.contains(address))) {
            return false;
        }

        return isPrivate(address);
    }

    /**
     * The local domain {@code name} is in, or null.
     */
    public String localDomainOf(
            final String name) {
        return Stream.concat(localDomains.stream(), reservedDomains.stream())
                .filter(d -> Names.isWithin(name, d))
                .findFirst()
                .orElse(null);
    }

    private static List<Cidr> cidrs(
            final String... cidrs) {
        final ImmutableList.Builder<Cidr> parsed = ImmutableList.builder();
        for (final String cidr : cidrs) {
            parsed.add(Cidr.parse(cidr));
        }

        return parsed.build();
    }

}
