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

package kona.entities.api.response.v1;

import com.fasterxml.jackson.annotation.JsonValue;
import kona.components.config.ConfigSummary;
import kona.engine.metrics.RateMeter;
import kona.entities.api.response.ApiResponse;

import javax.annotation.Nullable;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The bodies of {@code /api/v1/status}, {@code /api/v1/config}, {@code /api/v1/rate},
 * {@code /api/v1/cache/refresh}, and the API's errors.
 */
public final class StatusResponse {

    private StatusResponse() {
    }

    /**
     * What's running, and where it listens.
     *
     * <p>{@code version}: Kona's version. {@code buildNumber}: the Git revision it was built from.
     * {@code udp}: the UDP listener's address, "127.0.0.1:53". {@code tcp}: the TCP listener's
     * address. {@code transport}: the socket transport, "epoll" or "nio". {@code upstreams}: the
     * upstream servers. {@code upstreamTlsName}: the name the upstreams' TLS certificates must
     * have, when they're asked over TLS; null for plain DNS.
     */
    public record Status(
            String version,
            String buildNumber,
            String udp,
            String tcp,
            String transport,
            List<String> upstreams,
            @Nullable String upstreamTlsName) implements ApiResponse {

        public Status {
            checkNotNull(version, "Version cannot be null.");
            checkNotNull(buildNumber, "Build number cannot be null.");
            checkNotNull(udp, "UDP cannot be null.");
            checkNotNull(tcp, "TCP cannot be null.");
            checkNotNull(transport, "Transport cannot be null.");
            checkNotNull(upstreams, "Upstreams cannot be null.");
        }

    }

    /**
     * Every setting, grouped.
     */
    public record Configuration(
            List<ConfigSummary.Section> sections) implements ApiResponse {

        public Configuration {
            checkNotNull(sections, "Sections cannot be null.");
        }

    }

    /**
     * Cached answers forgotten and asked of upstream again.
     *
     * <p>{@code name}: the name, lower case. {@code type}: their record type. {@code copies}: how
     * many cached copies were forgotten: one for each way it was asked (with EDNS or without,
     * DNSSEC records wanted or not).
     */
    public record Refreshed(
            @Nullable String name,
            String type,
            int copies) implements ApiResponse {

        public Refreshed {
            checkNotNull(type, "Type cannot be null.");
        }

    }

    /**
     * The query rate, as is: {@code engine/} knows nothing of API responses.
     */
    public record Rate(
            @JsonValue RateMeter.Live live) implements ApiResponse {

        public Rate {
            checkNotNull(live, "Live cannot be null.");
        }

    }

    /**
     * A request the API can't answer.
     */
    public record Error(
            String error) implements ApiResponse {

        public Error {
            checkNotNull(error, "Error cannot be null.");
        }

    }

}
