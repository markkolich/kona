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

package kona.entities.api.response.v1;

import kona.components.config.ConfigSummary;

import java.util.List;

/**
 * The bodies of {@code /api/v1/status}, {@code /api/v1/config}, and the API's errors.
 */
public final class StatusResponse {

    private StatusResponse() {
    }

    /**
     * What's running, and where it listens.
     *
     * @param version Kona's version
     * @param buildNumber the Git revision it was built from
     * @param udp the UDP listener's address, "127.0.0.1:53"
     * @param tcp the TCP listener's address
     * @param transport the socket transport, "epoll" or "nio"
     * @param upstreams the upstream servers
     * @param upstreamTlsName the name the upstreams' TLS certificates must have, when they're asked
     *     over TLS; null for plain DNS
     */
    public record Status(
            String version,
            String buildNumber,
            String udp,
            String tcp,
            String transport,
            List<String> upstreams,
            String upstreamTlsName) {

    }

    /**
     * Every setting, grouped.
     */
    public record Configuration(
            List<ConfigSummary.Section> sections) {

    }

    /**
     * Cached answers forgotten and asked of upstream again.
     *
     * @param name the name, lower case
     * @param type their record type
     * @param copies how many cached copies were forgotten: one for each way it was asked (with
     *     EDNS or without, DNSSEC records wanted or not)
     */
    public record Refreshed(
            String name,
            String type,
            int copies) {

    }

    /**
     * A request the API can't answer.
     */
    public record Error(
            String error) {

    }

}
