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

package kona.controllers.api.v1;

import curacao.annotations.Controller;
import curacao.annotations.Injectable;
import curacao.annotations.Route;
import curacao.annotations.parameters.Path;
import curacao.annotations.parameters.Query;
import curacao.entities.CuracaoEntity;
import kona.components.KonaJacksonObjectMapper;
import kona.components.views.View;
import kona.components.views.Views;
import kona.controllers.api.AbstractApiController;
import kona.engine.dns.Names;
import kona.engine.dns.RecordTypes;
import kona.engine.metrics.RateMeter;
import kona.entities.api.response.ApiResponseEntity;
import kona.entities.api.response.v1.StatusResponse;
import org.apache.commons.lang3.StringUtils;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static curacao.annotations.Route.Method.GET;
import static curacao.core.servlet.HttpStatus.SC_BAD_REQUEST;
import static curacao.core.servlet.HttpStatus.SC_NOT_FOUND;

/**
 * The pages as JSON, as in Espresso: each route serves the record its page draws ({@link View}),
 * with values formatted for display.
 *
 * <pre>
 *   curl http://localhost:8080/kona/api/v1/overview
 *   curl http://localhost:8080/kona/api/v1/rate
 *   curl http://localhost:8080/kona/api/v1/queries
 *   curl 'http://localhost:8080/kona/api/v1/queries?after=1234'
 *   curl http://localhost:8080/kona/api/v1/hosts
 *   curl 'http://localhost:8080/kona/api/v1/lookup?name=example.com&amp;type=AAAA'
 *   curl http://localhost:8080/kona/api/v1/diagnostics
 * </pre>
 */
@Controller
public final class Dashboard extends AbstractApiController {

    private static final int DEFAULT_QUERIES = 200;

    private final Views views_;

    @Injectable
    public Dashboard(
            final KonaJacksonObjectMapper konaJacksonObjectMapper,
            final Views views) {
        super(konaJacksonObjectMapper);
        views_ = views;
    }

    @Route(value = "^/api/v1/overview$",
            methods = GET)
    public ApiResponseEntity<View.Overview> overview() throws Exception {
        return ok(views_.overview());
    }

    /**
     * Queries per second, each second of the last minute, oldest first: the overview's live chart,
     * which draws them itself and so takes plain numbers.
     */
    @Route(value = "^/api/v1/rate$",
            methods = GET)
    public ApiResponseEntity<RateMeter.Live> rate() throws Exception {
        return ok(views_.rate());
    }

    /**
     * The queries after sequence number {@code after} (all that are kept, without it), oldest
     * first, at most {@code limit} (200) of the newest of them: the live tail polls with the
     * newest it has seen.
     */
    @Route(value = "^/api/v1/queries$",
            methods = GET)
    public ApiResponseEntity<View.Queries> queries(
            @Query("after") final Long after,
            @Query("limit") final Integer limit) throws Exception {
        return ok(views_.queries(after == null ? 0L : after, limit == null ? DEFAULT_QUERIES : limit));
    }

    @Route(value = "^/api/v1/hosts$",
            methods = GET)
    public ApiResponseEntity<View.HostsFile> hosts() {
        return ok(views_.hosts());
    }

    /**
     * How Kona would answer {@code name}'s {@code type} (A) records now: from the hosts file,
     * blocked, not found locally, from the cache, or by asking upstream. Asks no one.
     */
    @Route(value = "^/api/v1/lookup$",
            methods = GET)
    public CuracaoEntity lookup(
            @Query("name") final String name,
            @Query("type") final String type) throws Exception {
        if (StringUtils.isBlank(name) || !Names.isValid(Names.normalize(name.trim()))) {
            return status(SC_BAD_REQUEST, new StatusResponse.Error("Give a name to look up, e.g. ?name=example.com"));
        }
        final int recordType = StringUtils.isBlank(type) ? RecordTypes.A : RecordTypes.parse(type);
        if (recordType < 0) {
            return status(SC_BAD_REQUEST, new StatusResponse.Error("Not a record type: " + type));
        }
        return ok(views_.lookup(name, recordType));
    }

    @Route(value = "^/api/v1/clients$",
            methods = GET)
    public ApiResponseEntity<View.Clients> clients() throws Exception {
        return ok(views_.clients());
    }

    /**
     * One client, by its address (percent-encoded in the path, as an IPv6 address may need).
     */
    @Route(value = "^/api/v1/clients/(?<address>[^/]+)$",
            methods = GET)
    public CuracaoEntity client(
            @Path("address") final String encodedAddress) throws Exception {
        final String address = decode(encodedAddress);
        final Optional<View.ClientDetail> client = views_.client(address);
        if (client.isEmpty()) {
            return status(SC_NOT_FOUND, new StatusResponse.Error("No queries from " + address + " since Kona started"));
        }
        return ok(client.get());
    }

    @Route(value = "^/api/v1/diagnostics$",
            methods = GET)
    public ApiResponseEntity<View.Diagnostics> diagnostics() throws Exception {
        return ok(views_.diagnostics());
    }

    private static String decode(
            final String segment) {
        try {
            return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (final IllegalArgumentException e) {
            // A malformed escape: taken as written, which then simply matches no client.
            return segment;
        }
    }

}
