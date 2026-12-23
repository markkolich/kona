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

import kona.engine.dns.resolve.Rules;
import kona.engine.net.Cidr;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Everything about answering DNS, from {@code kona.dns}, {@code kona.hosts},
 * {@code kona.upstream}, {@code kona.cache} and {@code kona.rules}.
 */
public interface DnsConfig {

    /**
     * Where Kona listens, on both UDP and TCP.
     */
    InetSocketAddress getBind();

    /**
     * The networks whose queries are answered; everything else is ignored.
     */
    List<Cidr> getAllow();

    /**
     * The forwarders whose queries are counted as from the address in their EDNS Client Subnet
     * option, e.g. a VPN server for its devices.
     */
    List<Cidr> getClientSubnetFrom();

    /**
     * Whether sockets may use Netty's native epoll transport where it's available (64-bit Linux).
     */
    boolean isNativeTransport();

    Duration getTcpIdleTimeout();

    int getTcpMaxConnections();

    /**
     * The most TCP connections one client may have open at once; a forwarder in
     * {@link #getClientSubnetFrom} isn't held to it.
     */
    int getTcpMaxConnectionsPerClient();

    Path getHostsFile();

    /**
     * The TTL of answers from the hosts file: dnsmasq's local-ttl.
     */
    Duration getHostsTtl();

    /**
     * How often to check the hosts file for changes; zero never does.
     */
    Duration getHostsReloadInterval();

    /**
     * The upstream servers, every one asked every question.
     */
    List<InetSocketAddress> getUpstreams();

    /**
     * With a name, every upstream is asked over TLS (DNS over TLS, RFC 7858), its certificate
     * checked for that name, which goes as SNI too; empty for plain DNS.
     */
    Optional<String> getUpstreamTlsName();

    Duration getUpstreamTimeout();

    int getUpstreamMaxPending();

    /**
     * The most of the questions waiting on upstream that one client may have asked, at most
     * {@link #getUpstreamMaxPending}.
     */
    int getUpstreamMaxPendingPerClient();

    int getCacheSize();

    Duration getCacheMinTtl();

    Duration getCacheMaxTtl();

    boolean isCacheNegative();

    /**
     * How long a "no records" answer is kept at least, whatever its SOA says; zero for as it says.
     */
    Duration getCacheNoRecordsMinTtl();

    /**
     * How long a "not found" (NXDOMAIN) answer is kept at least, whatever its SOA says; zero for as
     * it says.
     */
    Duration getCacheNotFoundMinTtl();

    /**
     * How long a "no records" answer with no SOA is kept, as if its SOA said so; zero for not at all.
     */
    Duration getCacheNoRecordsWithoutSoaTtl();

    /**
     * How long past its TTL an answer is kept to be served stale; zero for never.
     */
    Duration getCacheStale();

    /**
     * Whether an expired answer still kept ({@link #getCacheStale}) is served stale whenever it's
     * asked for, and refreshed from upstream behind it, rather than only when upstream fails.
     */
    boolean isCacheServeExpired();

    boolean isCachePrefetch();

    Rules getRules();

    int getQueryLogSize();

    /**
     * Where the cache, the charts' history and the query log are kept across restarts, or null to
     * keep nothing.
     */
    Path getStateDir();

    Duration getStateSaveInterval();

}
