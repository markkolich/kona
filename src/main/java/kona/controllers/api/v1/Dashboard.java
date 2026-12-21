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

import curacao.annotations.Controller;
import curacao.annotations.Injectable;
import curacao.annotations.Route;
import curacao.annotations.parameters.Path;
import curacao.annotations.parameters.Query;
import curacao.annotations.parameters.RequestBody;
import kona.components.views.Cache;
import kona.components.views.ClientDetail;
import kona.components.views.Clients;
import kona.components.views.Diagnostics;
import kona.components.views.HostsFile;
import kona.components.views.Lookup;
import kona.components.views.Overview;
import kona.components.views.Queries;
import kona.components.views.Views;
import kona.controllers.AbstractController;
import kona.engine.dns.Names;
import kona.engine.dns.RecordTypes;
import kona.entities.api.request.v1.CacheRefreshRequest;
import kona.entities.api.response.v1.StatusResponse;
import kona.exceptions.api.ApiBadRequestException;
import kona.exceptions.api.ApiNotFoundException;
import kona.filters.JsonContentTypeFilter;
import org.apache.commons.lang3.StringUtils;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static curacao.annotations.Route.Method.GET;
import static curacao.annotations.Route.Method.POST;

/**
 * The pages as JSON: each route serves the record its page draws (a record in {@code components/views}),
 * with values formatted for display.
 *
 * <pre>
 *   curl -u foobar http://localhost:8080/kona/api/v1/overview
 *   curl -u foobar http://localhost:8080/kona/api/v1/rate
 *   curl -u foobar http://localhost:8080/kona/api/v1/queries
 *   curl 'http://localhost:8080/kona/api/v1/queries?after=1234'
 *   curl -u foobar http://localhost:8080/kona/api/v1/hosts
 *   curl 'http://localhost:8080/kona/api/v1/cache?filter=example&amp;show=blocked'
 *   curl -u foobar -X POST -H 'Content-Type: application/json' -d '{"name": "example.com", "type": "A"}' \
 *       http://localhost:8080/kona/api/v1/cache/refresh
 *   curl 'http://localhost:8080/kona/api/v1/lookup?name=example.com&amp;type=AAAA'
 *   curl -u foobar http://localhost:8080/kona/api/v1/diagnostics
 * </pre>
 */
@Controller
public final class Dashboard extends AbstractController {

    private static final int DEFAULT_QUERIES = 200;
    private static final int DEFAULT_CACHE_ENTRIES = 500;

    private final Views views_;

    @Injectable
    public Dashboard(
            final Views views) {
        views_ = views;
    }

    @Route(value = "^/api/v1/overview$",
            methods = GET)
    public Overview overview() throws Exception {
        return views_.overview();
    }

    /**
     * Queries per second, each second of the last minute, oldest first: the overview's live chart,
     * which draws them itself and so takes plain numbers.
     */
    @Route(value = "^/api/v1/rate$",
            methods = GET)
    public StatusResponse.Rate rate() throws Exception {
        return new StatusResponse.Rate(views_.rate());
    }

    /**
     * The queries after sequence number {@code after} (all that are kept, without it), oldest
     * first, at most {@code limit} (200) of the newest of them: the live tail polls with the
     * newest it has seen.
     */
    @Route(value = "^/api/v1/queries$",
            methods = GET)
    public Queries queries(
            @Query("after") final Long after,
            @Query("limit") final Integer limit) throws Exception {
        return views_.queries(after == null ? 0L : after, limit == null ? DEFAULT_QUERIES : limit);
    }

    @Route(value = "^/api/v1/hosts$",
            methods = GET)
    public HostsFile hosts() {
        return views_.hosts();
    }

    /**
     * How Kona would answer {@code name}'s {@code type} (A) records now: from the hosts file,
     * blocked, not found locally, from the cache, or by asking upstream. Asks no one.
     */
    @Route(value = "^/api/v1/lookup$",
            methods = GET)
    public Lookup lookup(
            @Query("name") final String name,
            @Query("type") final String type) throws Exception {
        if (StringUtils.isBlank(name) || !Names.isValid(Names.normalize(name.trim()))) {
            throw new ApiBadRequestException("Give a name to look up, e.g. ?name=example.com");
        }

        final int recordType = StringUtils.isBlank(type) ? RecordTypes.A : RecordTypes.parse(type);
        if (recordType < 0) {
            throw new ApiBadRequestException("Not a record type: " + type);
        }

        return views_.lookup(name, recordType);
    }

    @Route(value = "^/api/v1/clients$",
            methods = GET)
    public Clients clients() throws Exception {
        return views_.clients();
    }

    /**
     * One client, by its address (percent-encoded in the path, as an IPv6 address may need).
     */
    @Route(value = "^/api/v1/clients/(?<address>[^/]+)$",
            methods = GET)
    public ClientDetail client(
            @Path("address") final String encodedAddress) throws Exception {
        final String address = decode(encodedAddress);
        final Optional<ClientDetail> client = views_.client(address);
        if (client.isEmpty()) {
            throw new ApiNotFoundException("No queries from " + address + " since Kona started");
        }

        return client.get();
    }

    /**
     * What the cache holds, newest first: at most {@code limit} (500) answers whose name or records
     * contain {@code filter}, of those {@code show} (all) lists: all, answers, blocked, negative or
     * expired.
     */
    @Route(value = "^/api/v1/cache$",
            methods = GET)
    public Cache cache(
            @Query("filter") final String filter,
            @Query("show") final String show,
            @Query("limit") final Integer limit) throws Exception {
        final Optional<Views.CacheShow> which = StringUtils.isBlank(show)
                ? Optional.of(Views.CacheShow.ALL)
                : Views.CacheShow.of(show.trim());
        if (which.isEmpty()) {
            throw new ApiBadRequestException("Show all, answers, blocked, negative or expired");
        }

        return views_.cache(filter, which.get(), limit == null ? DEFAULT_CACHE_ENTRIES : limit);
    }

    /**
     * Forgets the cached answers to a name's records of a type and asks upstream again now, as
     * JSON: {@code {"name": "example.com", "type": "A"}}. Only with {@code Content-Type:
     * application/json} ({@code JsonContentTypeFilter}), which a form on another site can't send,
     * nor a script without the browser first asking (and Kona not agreeing).
     */
    @Route(value = "^/api/v1/cache/refresh$",
            methods = POST,
            filters = JsonContentTypeFilter.class)
    public StatusResponse.Refreshed refresh(
            @RequestBody final CacheRefreshRequest request) throws Exception {
        final String trimmed = request == null || StringUtils.isBlank(request.name()) ? null : request.name().trim();
        final String name = trimmed == null ? null : Names.normalize(trimmed);
        if (name == null || !Names.isValid(name)) {
            throw new ApiBadRequestException("Give a name to refresh, e.g. "
                    + "{\"name\": \"example.com\", \"type\": \"A\"}");
        }

        final int type = StringUtils.isBlank(request.type()) ? RecordTypes.A : RecordTypes.parse(request.type());
        if (type < 0) {
            throw new ApiBadRequestException("Not a record type: " + request.type());
        }

        final int refreshed = views_.refresh(name, type);
        if (refreshed == 0) {
            throw new ApiNotFoundException("No " + RecordTypes.name(type) + " answer for "
                    + name + " in the cache");
        }

        return new StatusResponse.Refreshed(name, RecordTypes.name(type), refreshed);
    }

    @Route(value = "^/api/v1/diagnostics$",
            methods = GET)
    public Diagnostics diagnostics() throws Exception {
        return views_.diagnostics();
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
