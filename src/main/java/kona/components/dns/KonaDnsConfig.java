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
import com.google.common.net.HostAndPort;
import com.google.common.net.InetAddresses;
import com.google.common.net.InternetDomainName;
import com.typesafe.config.Config;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import kona.components.config.KonaConfig;
import kona.engine.dns.resolve.Rules;
import kona.engine.net.Cidr;
import kona.exceptions.KonaException;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Reads and checks the DNS settings. Addresses must be IP literals: Kona is the resolver, so it
 * can't look its own upstreams up.
 */
@Component
public final class KonaDnsConfig implements DnsConfig {

    private static final int DNS_PORT = 53;
    private static final int DNS_OVER_TLS_PORT = 853;
    private static final int MAX_UPSTREAMS = 8;

    private final InetSocketAddress bind_;
    private final List<Cidr> allow_;
    private final List<Cidr> clientSubnetFrom_;
    private final boolean nativeTransport_;
    private final Duration tcpIdleTimeout_;
    private final int tcpMaxConnections_;
    private final int tcpMaxConnectionsPerClient_;
    private final Path hostsFile_;
    private final Duration hostsTtl_;
    private final Duration hostsReloadInterval_;
    private final List<InetSocketAddress> upstreams_;
    private final String upstreamTlsName_;
    private final Duration upstreamTimeout_;
    private final int upstreamMaxPending_;
    private final int upstreamMaxPendingPerClient_;
    private final int cacheSize_;
    private final Duration cacheMinTtl_;
    private final Duration cacheMaxTtl_;
    private final boolean cacheNegative_;
    private final Duration cacheNoRecordsMinTtl_;
    private final Duration cacheNotFoundMinTtl_;
    private final Duration cacheNoRecordsWithoutSoaTtl_;
    private final Duration cacheStale_;
    private final boolean cacheServeExpired_;
    private final boolean cachePrefetch_;
    private final Rules rules_;
    private final int queryLogSize_;
    private final Path stateDir_;
    private final Duration stateSaveInterval_;

    @Injectable
    public KonaDnsConfig(
            final KonaConfig konaConfig) {
        this(konaConfig.getKonaConfig());
    }

    /* package */ KonaDnsConfig(
            final Config config) {
        bind_ = socketAddress("dns.bind", config.getString("dns.bind"), -1);
        allow_ = cidrs("dns.allow", config.getStringList("dns.allow"));
        clientSubnetFrom_ = cidrs("dns.client-subnet-from", config.getStringList("dns.client-subnet-from"));
        nativeTransport_ = transport(config.getString("dns.transport"));
        tcpIdleTimeout_ = positive("dns.tcp.idle-timeout", config.getDuration("dns.tcp.idle-timeout"));
        tcpMaxConnections_ = atLeastOne("dns.tcp.max-connections", config.getInt("dns.tcp.max-connections"));
        tcpMaxConnectionsPerClient_ = atMost("dns.tcp.max-connections-per-client",
                config.getInt("dns.tcp.max-connections-per-client"), "dns.tcp.max-connections", tcpMaxConnections_);
        hostsFile_ = Path.of(config.getString("hosts.file"));
        hostsTtl_ = config.getDuration("hosts.ttl");
        hostsReloadInterval_ = config.getDuration("hosts.reload-interval");
        upstreamTlsName_ = tlsName(config.getString("upstream.tls-name"));
        upstreams_ = upstreams(config.getStringList("upstream.servers"), bind_,
                upstreamTlsName_ == null ? DNS_PORT : DNS_OVER_TLS_PORT);
        upstreamTimeout_ = positive("upstream.timeout", config.getDuration("upstream.timeout"));
        upstreamMaxPending_ = atLeastOne("upstream.max-pending", config.getInt("upstream.max-pending"));
        upstreamMaxPendingPerClient_ = atMost("upstream.max-pending-per-client",
                config.getInt("upstream.max-pending-per-client"), "upstream.max-pending", upstreamMaxPending_);
        cacheSize_ = config.getInt("cache.size");
        cacheMinTtl_ = config.getDuration("cache.min-ttl");
        cacheMaxTtl_ = config.getDuration("cache.max-ttl");
        if (cacheSize_ < 0 || cacheMinTtl_.compareTo(cacheMaxTtl_) > 0) {
            throw new KonaException("'kona.cache.size' must be 0 or more, and 'kona.cache.min-ttl' at most "
                    + "'kona.cache.max-ttl'");
        }

        cacheNegative_ = config.getBoolean("cache.negative");
        cacheNoRecordsMinTtl_ = negativeMinTtl(config, "cache.no-records-min-ttl", cacheMaxTtl_);
        cacheNotFoundMinTtl_ = negativeMinTtl(config, "cache.not-found-min-ttl", cacheMaxTtl_);
        cacheNoRecordsWithoutSoaTtl_ = negativeMinTtl(config, "cache.no-records-without-soa-ttl", cacheMaxTtl_);
        cacheStale_ = config.getDuration("cache.stale");
        if (cacheStale_.isNegative()) {
            throw new KonaException("'kona.cache.stale' must be 0 or more");
        }

        cacheServeExpired_ = config.getBoolean("cache.serve-expired");
        cachePrefetch_ = config.getBoolean("cache.prefetch");
        rules_ = new Rules(
                config.getBoolean("rules.domain-needed"),
                config.getBoolean("rules.bogus-priv"),
                domains("rules.local-domains", config.getStringList("rules.local-domains")),
                domains("rules.reserved-domains", config.getStringList("rules.reserved-domains")),
                config.getBoolean("rules.rebind-protection"),
                config.getBoolean("rules.rebind-localhost-ok"),
                domains("rules.rebind-ok-domains", config.getStringList("rules.rebind-ok-domains")));
        queryLogSize_ = atLeastOne("query-log.size", config.getInt("query-log.size"));
        final String stateDir = config.getString("state.dir").trim();
        stateDir_ = stateDir.isEmpty() ? null : Paths.get(stateDir);
        stateSaveInterval_ = positive("state.save-interval", config.getDuration("state.save-interval"));
    }

    /**
     * Parses "address:port", "[ipv6]:port" or a bare address (with {@code defaultPort}, or an error
     * if it's -1).
     */
    /* package */ static InetSocketAddress socketAddress(
            final String key,
            final String value,
            final int defaultPort) {
        final HostAndPort hostAndPort;
        try {
            hostAndPort = HostAndPort.fromString(value.trim());
        } catch (final IllegalArgumentException e) {
            throw new KonaException("'kona." + key + "' is not an address: " + value, e);
        }

        if (!InetAddresses.isInetAddress(hostAndPort.getHost())) {
            throw new KonaException("'kona." + key + "' must be an IP address, not a name: " + value);
        }

        if (!hostAndPort.hasPort() && defaultPort < 0) {
            throw new KonaException("'kona." + key + "' needs a port, e.g. \"127.0.0.1:53\": " + value);
        }

        return new InetSocketAddress(InetAddresses.forString(hostAndPort.getHost()),
                hostAndPort.getPortOrDefault(defaultPort));
    }

    /**
     * Parses the upstreams, refusing any that is Kona itself: forwarding to itself would loop.
     */
    /* package */ static List<InetSocketAddress> upstreams(
            final List<String> values,
            final InetSocketAddress bind,
            final int defaultPort) {
        if (values.isEmpty() || values.size() > MAX_UPSTREAMS) {
            throw new KonaException("'kona.upstream.servers' must list 1 to " + MAX_UPSTREAMS + " servers");
        }

        final ImmutableList.Builder<InetSocketAddress> upstreams = ImmutableList.builder();
        for (final String value : values) {
            final InetSocketAddress upstream = socketAddress("upstream.servers", value, defaultPort);
            if (isItself(upstream, bind)) {
                throw new KonaException("'kona.upstream.servers' has " + value + ", which is Kona itself "
                        + "(kona.dns.bind): queries would go round in circles");
            }

            upstreams.add(upstream);
        }

        return upstreams.build();
    }

    /**
     * The name every upstream's TLS certificate must have, sent as SNI too; null for none (plain DNS).
     */
    @Nullable
    /* package */ static String tlsName(
            final String value) {
        final String name = value.trim().toLowerCase(Locale.ROOT);
        if (name.isEmpty()) {
            return null;
        }

        if (InetAddresses.isInetAddress(name) || name.endsWith(".") || !InternetDomainName.isValid(name)
                || !name.contains(".")) {
            throw new KonaException("'kona.upstream.tls-name' must be a host name, e.g. "
                    + "\"abc123.dns.nextdns.io\": " + value);
        }

        return name;
    }

    @Override
    public InetSocketAddress getBind() {
        return bind_;
    }

    @Override
    public List<Cidr> getAllow() {
        return allow_;
    }

    @Override
    public List<Cidr> getClientSubnetFrom() {
        return clientSubnetFrom_;
    }

    @Override
    public boolean isNativeTransport() {
        return nativeTransport_;
    }

    @Override
    public Duration getTcpIdleTimeout() {
        return tcpIdleTimeout_;
    }

    @Override
    public int getTcpMaxConnections() {
        return tcpMaxConnections_;
    }

    @Override
    public int getTcpMaxConnectionsPerClient() {
        return tcpMaxConnectionsPerClient_;
    }

    @Override
    public Path getHostsFile() {
        return hostsFile_;
    }

    @Override
    public Duration getHostsTtl() {
        return hostsTtl_;
    }

    @Override
    public Duration getHostsReloadInterval() {
        return hostsReloadInterval_;
    }

    @Override
    public List<InetSocketAddress> getUpstreams() {
        return upstreams_;
    }

    @Override
    public Optional<String> getUpstreamTlsName() {
        return Optional.ofNullable(upstreamTlsName_);
    }

    @Override
    public Duration getUpstreamTimeout() {
        return upstreamTimeout_;
    }

    @Override
    public int getUpstreamMaxPending() {
        return upstreamMaxPending_;
    }

    @Override
    public int getUpstreamMaxPendingPerClient() {
        return upstreamMaxPendingPerClient_;
    }

    @Override
    public int getCacheSize() {
        return cacheSize_;
    }

    @Override
    public Duration getCacheMinTtl() {
        return cacheMinTtl_;
    }

    @Override
    public Duration getCacheMaxTtl() {
        return cacheMaxTtl_;
    }

    @Override
    public boolean isCacheNegative() {
        return cacheNegative_;
    }

    @Override
    public Duration getCacheNoRecordsMinTtl() {
        return cacheNoRecordsMinTtl_;
    }

    @Override
    public Duration getCacheNotFoundMinTtl() {
        return cacheNotFoundMinTtl_;
    }

    @Override
    public Duration getCacheNoRecordsWithoutSoaTtl() {
        return cacheNoRecordsWithoutSoaTtl_;
    }

    @Override
    public Duration getCacheStale() {
        return cacheStale_;
    }

    @Override
    public boolean isCacheServeExpired() {
        return cacheServeExpired_;
    }

    @Override
    public boolean isCachePrefetch() {
        return cachePrefetch_;
    }

    @Override
    public Rules getRules() {
        return rules_;
    }

    @Override
    public int getQueryLogSize() {
        return queryLogSize_;
    }

    @Override
    public Path getStateDir() {
        return stateDir_;
    }

    @Override
    public Duration getStateSaveInterval() {
        return stateSaveInterval_;
    }

    private static boolean isItself(
            final InetSocketAddress upstream,
            final InetSocketAddress bind) {
        if (upstream.getPort() != bind.getPort()) {
            return false;
        }

        final InetAddress address = upstream.getAddress();
        if (address.equals(bind.getAddress())) {
            return true;
        }

        if (!bind.getAddress().isAnyLocalAddress()) {
            return false;
        }

        try {
            return address.isLoopbackAddress() || address.isAnyLocalAddress()
                    || NetworkInterface.getByInetAddress(address) != null;
        } catch (final SocketException e) {
            return false;
        }
    }

    private static List<Cidr> cidrs(
            final String key,
            final List<String> values) {
        final ImmutableList.Builder<Cidr> cidrs = ImmutableList.builder();
        for (final String value : values) {
            try {
                cidrs.add(Cidr.parse(value));
            } catch (final IllegalArgumentException e) {
                throw new KonaException("'kona." + key + "' has an invalid network: " + value, e);
            }
        }

        return cidrs.build();
    }

    private static List<String> domains(
            final String key,
            final List<String> values) {
        final ImmutableList.Builder<String> domains = ImmutableList.builder();
        for (final String value : values) {
            String domain = value.trim().toLowerCase(Locale.ROOT);
            domain = domain.startsWith(".") ? domain.substring(1) : domain;
            domain = domain.endsWith(".") ? domain.substring(0, domain.length() - 1) : domain;
            if (domain.isEmpty()) {
                throw new KonaException("'kona." + key + "' has an empty domain");
            }

            domains.add(domain);
        }

        return domains.build();
    }

    private static boolean transport(
            final String value) {
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "auto" -> true;
            case "nio" -> false;
            default -> throw new KonaException("'kona.dns.transport' must be \"auto\" or \"nio\": " + value);
        };
    }

    private static Duration positive(
            final String key,
            final Duration value) {
        if (value.isNegative() || value.isZero()) {
            throw new KonaException("'kona." + key + "' must be more than zero");
        }

        return value;
    }

    /**
     * A negative answer's least lifetime: 0 or more, at most {@code maxTtl}.
     */
    private static Duration negativeMinTtl(
            final Config config,
            final String key,
            final Duration maxTtl) {
        final Duration value = config.getDuration(key);
        if (value.isNegative() || value.compareTo(maxTtl) > 0) {
            throw new KonaException("'kona." + key + "' must be 0 or more, and at most 'kona.cache.max-ttl'");
        }

        return value;
    }

    private static int atLeastOne(
            final String key,
            final int value) {
        if (value < 1) {
            throw new KonaException("'kona." + key + "' must be 1 or more");
        }

        return value;
    }

    /**
     * {@code value}, a share of {@code limitKey}'s {@code limit}: 1 to that.
     */
    private static int atMost(
            final String key,
            final int value,
            final String limitKey,
            final int limit) {
        if (value < 1 || value > limit) {
            throw new KonaException("'kona." + key + "' must be 1 or more, and at most 'kona." + limitKey + "'");
        }

        return value;
    }

}
