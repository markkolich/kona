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

package kona.controllers.api.v1;

import com.google.common.collect.ImmutableList;
import com.google.common.net.InetAddresses;
import com.kolich.buildversion.BuildVersion;
import curacao.annotations.Controller;
import curacao.annotations.Injectable;
import curacao.annotations.Route;
import kona.components.config.ConfigSummary;
import kona.components.dns.DnsServer;
import kona.controllers.AbstractController;
import kona.entities.api.response.v1.StatusResponse;

import java.net.InetSocketAddress;
import java.util.List;

import static curacao.annotations.Route.Method.GET;

/**
 * What's running and how it's configured.
 *
 * <pre>
 *   curl -u foobar http://localhost:8080/kona/api/v1/status
 *   curl -u foobar http://localhost:8080/kona/api/v1/config
 * </pre>
 */
@Controller
public final class Status extends AbstractController {

    private final DnsServer dns_;
    private final ConfigSummary configSummary_;

    @Injectable
    public Status(
            final DnsServer dns,
            final ConfigSummary configSummary) {
        dns_ = dns;
        configSummary_ = configSummary;
    }

    @Route(value = "^/api/v1/status$",
            methods = GET)
    public StatusResponse.Status status() {
        final BuildVersion buildVersion = BuildVersion.getInstance();
        final String tlsName = dns_.getForwarder().getTlsName().orElse(null);
        final List<String> upstreams = dns_.getUpstreams().stream()
                .map(Status::address)
                .collect(ImmutableList.toImmutableList());

        return new StatusResponse.Status(buildVersion.getVersion(), buildVersion.getBuildNumber(),
                address(dns_.getUdpAddress()), address(dns_.getTcpAddress()), dns_.getTransport(), upstreams,
                tlsName);
    }

    /**
     * Every setting, each with where its value came from ("default" or the config file).
     */
    @Route(value = "^/api/v1/config$",
            methods = GET)
    public StatusResponse.Configuration config() {
        return new StatusResponse.Configuration(configSummary_.getSections());
    }

    /**
     * An address as host:port, an IPv6 host in brackets.
     */
    private static String address(
            final InetSocketAddress address) {
        final String host = InetAddresses.toAddrString(address.getAddress());
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + address.getPort();
    }

}
