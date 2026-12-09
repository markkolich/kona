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

package kona.components.config;

import com.google.common.collect.ImmutableList;
import com.google.common.net.InetAddresses;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigOrigin;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import kona.components.dns.DnsConfig;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Every setting, for the configuration page and {@code api/v1/config}: each with
 * where its value came from (Kona's defaults, the config file, or system properties), and, for
 * those that replace one, the dnsmasq option it stands in for.
 *
 * <p>The configuration is read once at startup, so this is built once too.
 */
@Component
public final class ConfigSummary {

    /**
     * Where the defaults live: {@code src/main/resources/application.conf}.
     */
    private static final String DEFAULTS_RESOURCE = "application.conf";
    private static final String DEFAULT = "default";
    private static final String ON = "on";
    private static final String OFF = "off";
    private static final String NONE = "none";
    private static final String PREFIX = "kona.";

    private final Config config_;
    private final List<Section> sections_;

    /**
     * One setting.
     *
     * @param key the full config key, e.g. {@code kona.rules.domain-needed}
     * @param label what it is, in words
     * @param value its value, formatted for reading
     * @param source where the value came from: "default", the config file's name (e.g.
     *     "kona.conf"), or "system properties"
     * @param dnsmasq the dnsmasq option it replaces, e.g. "domain-needed", or null
     */
    public record Setting(
            String key,
            String label,
            String value,
            String source,
            String dnsmasq) {

    }

    /**
     * A group of settings.
     */
    public record Section(
            String name,
            List<Setting> settings) {

    }

    @Injectable
    public ConfigSummary(
            final KonaConfig konaConfig,
            final DnsConfig dns) {
        config_ = konaConfig.getKonaConfig();
        sections_ = ImmutableList.of(
                new Section("Listening", ImmutableList.of(
                        setting("dns.bind", "UDP and TCP on", address(dns.getBind()), "interface"),
                        setting("dns.allow", "Answers queries from", String.join(", ",
                                dns.getAllow().stream().map(Object::toString).toList()), "local-service"),
                        setting("dns.client-subnet-from", "Clients named by EDNS Client Subnet from",
                                dns.getClientSubnetFrom().isEmpty() ? "nobody" : String.join(", ",
                                        dns.getClientSubnetFrom().stream().map(Object::toString).toList()),
                                null),
                        setting("dns.transport", "Socket transport",
                                dns.isNativeTransport() ? "auto (epoll where available)" : "nio", null),
                        setting("dns.tcp.idle-timeout", "Idle TCP connections closed after",
                                raw("dns.tcp.idle-timeout"), null),
                        setting("dns.tcp.max-connections", "TCP connections, at most",
                                String.valueOf(dns.getTcpMaxConnections()), null))),
                new Section("Hosts file", ImmutableList.of(
                        setting("hosts.file", "Read from", dns.getHostsFile().toString(), null),
                        setting("hosts.ttl", "Answers' TTL", raw("hosts.ttl"), "local-ttl"),
                        setting("hosts.reload-interval", "Checked for changes every",
                                dns.getHostsReloadInterval().isZero() ? "never" : raw("hosts.reload-interval"),
                                null))),
                new Section("Upstream", ImmutableList.of(
                        setting("upstream.servers", "Servers, all asked at once", dns.getUpstreams().stream()
                                .map(ConfigSummary::address).collect(Collectors.joining(", ")), "server, all-servers"),
                        setting("upstream.tls-name", "Asked over TLS, certificates for",
                                dns.getUpstreamTlsName().orElse("no: plain DNS"), null),
                        setting("upstream.timeout", "Gives up after", raw("upstream.timeout"), null),
                        setting("upstream.max-pending", "Questions waiting, at most",
                                String.valueOf(dns.getUpstreamMaxPending()), "dns-forward-max"))),
                new Section("Cache", ImmutableList.of(
                        setting("cache.size", "Answers kept, at most", String.valueOf(dns.getCacheSize()),
                                "cache-size"),
                        setting("cache.min-ttl", "Kept at least", raw("cache.min-ttl"), "min-cache-ttl"),
                        setting("cache.max-ttl", "Kept at most", raw("cache.max-ttl"), "max-cache-ttl"),
                        setting("cache.negative", "Not-found answers cached", onOff(dns.isCacheNegative()),
                                "no-negcache, when off"),
                        setting("cache.no-records-min-ttl", "No-records answers kept at least",
                                raw("cache.no-records-min-ttl"), null),
                        setting("cache.not-found-min-ttl", "Not-found answers kept at least",
                                raw("cache.not-found-min-ttl"), null),
                        setting("cache.no-records-without-soa-ttl", "No-records answers without an SOA kept",
                                raw("cache.no-records-without-soa-ttl"), "neg-ttl"),
                        setting("cache.stale", "Expired answers kept to serve, for", raw("cache.stale"),
                                "use-stale-cache=<max age> (2.90), with serve-expired on"),
                        setting("cache.serve-expired", "Expired answers served at once, then refreshed",
                                onOff(dns.isCacheServeExpired()), "use-stale-cache (2.90); when off, served "
                                        + "only once upstream fails"),
                        setting("cache.prefetch", "Answers in use refreshed before they expire",
                                onOff(dns.isCachePrefetch()), null))),
                new Section("Kept across restarts", ImmutableList.of(
                        setting("state.dir", "Saved in", dns.getStateDir() == null ? "nowhere: off"
                                : dns.getStateDir().toString(), null),
                        setting("state.save-interval", "Saved every", raw("state.save-interval"), null))),
                new Section("Rules", ImmutableList.of(
                        setting("rules.domain-needed", "Plain names never sent upstream",
                                onOff(dns.getRules().domainNeeded()), "domain-needed"),
                        setting("rules.bogus-priv", "Reverse lookups of private addresses stay here",
                                onOff(dns.getRules().bogusPriv()), "bogus-priv"),
                        setting("rules.local-domains", "Local domains, only from the hosts file",
                                list(dns.getRules().localDomains()), "local=/domain/"),
                        setting("rules.reserved-domains", "Reserved domains, only from the hosts file",
                                list(dns.getRules().reservedDomains()), "local=/domain/"),
                        setting("rules.rebind-protection", "Private addresses from upstream dropped",
                                onOff(dns.getRules().rebindProtection()), "stop-dns-rebind"),
                        setting("rules.rebind-localhost-ok", "...except loopback",
                                onOff(dns.getRules().rebindLocalhostOk()), "rebind-localhost-ok"),
                        setting("rules.rebind-ok-domains", "...and for these domains",
                                list(dns.getRules().rebindOkDomains()), "rebind-domain-ok"),
                        setting("query-log.size", "Queries kept for the pages",
                                String.valueOf(dns.getQueryLogSize()), null))));
    }

    public List<Section> getSections() {
        return sections_;
    }

    private Setting setting(
            final String path,
            final String label,
            final String value,
            final String dnsmasq) {
        return new Setting(PREFIX + path, label, value, source(config_.getValue(path).origin()), dnsmasq);
    }

    private String raw(
            final String path) {
        return config_.getString(path);
    }

    /* package */ static String source(
            final ConfigOrigin origin) {
        if (DEFAULTS_RESOURCE.equals(origin.resource())) {
            return DEFAULT;
        }
        if (origin.filename() != null) {
            return Path.of(origin.filename()).getFileName().toString();
        }
        return origin.resource() != null ? origin.resource() : origin.description();
    }

    private static String onOff(
            final boolean value) {
        return value ? ON : OFF;
    }

    private static String list(
            final List<String> values) {
        return values.isEmpty() ? NONE : String.join(", ", values);
    }

    private static String address(
            final InetSocketAddress address) {
        final String host = InetAddresses.toAddrString(address.getAddress());
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + address.getPort();
    }

}
