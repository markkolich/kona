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

package kona;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.net.HttpHeaders;
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The cache page's refresh: a name upstream blocked, then allowed there, is forgotten and asked
 * again at once, rather than still blocked here until its cached answer expires.
 */
public final class CacheRefreshEndToEndTest extends AbstractEndToEndTest {

    private static final String JSON = "application/json";

    /**
     * What upstream answers for every name: 0.0.0.0 while it blocks them.
     */
    private final AtomicReference<String> address_;

    public CacheRefreshEndToEndTest() {
        super("kona-test.conf");
        address_ = new AtomicReference<>("0.0.0.0");
    }

    @BeforeEach
    public void blockEverything() {
        address_.set("0.0.0.0");
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, address_.get())), ImmutableList.of())));
    }

    @Test
    public void asksUpstreamAgainForEveryCopyOfTheAnswerTest() throws Exception {
        // Asked without DNSSEC records and with: cached twice.
        assertEquals(ImmutableList.of(), ask(TestDns.query(50, "allowed.example.com", TestDns.A)));
        assertEquals(ImmutableList.of(), ask(TestDns.ednsQuery(51, "allowed.example.com", TestDns.A, 1232, true)));
        assertEquals(2L, upstream_.count("allowed.example.com"));
        assertEquals(ImmutableList.of(), ask(TestDns.ednsQuery(52, "allowed.example.com", TestDns.A, 1232, false)),
                "still blocked");
        assertEquals(2L, upstream_.count("allowed.example.com"), "from the cache, with EDNS or without");

        // Allowed upstream: refreshed, in any case and with a trailing dot, it's asked again at once.
        address_.set("192.0.2.9");
        final HttpResponse<String> refreshed = post("/cache/refresh", JSON,
                "{\"name\": \"Allowed.Example.com.\", \"type\": \"a\"}");
        assertEquals(200, refreshed.statusCode(), refreshed.body());
        final JsonNode body = MAPPER.readTree(refreshed.body());
        assertEquals("allowed.example.com", body.path("name").asText());
        assertEquals("A", body.path("type").asText());
        assertEquals(2, body.path("copies").asInt());
        assertEquals(4L, upstream_.awaitCount("allowed.example.com", 4L), "both copies asked again");

        // The fresh answers are cached: no client waited, and none asks upstream now.
        assertEquals(ImmutableList.of("192.0.2.9"), ask(TestDns.query(53, "allowed.example.com", TestDns.A)));
        assertEquals(ImmutableList.of("192.0.2.9"),
                ask(TestDns.ednsQuery(54, "allowed.example.com", TestDns.A, 1232, true)));
        assertEquals(4L, upstream_.count("allowed.example.com"));
        final JsonNode cache = getJson("/cache?filter=allowed.example.com");
        assertEquals(2, cache.path("matched").asInt());
        cache.path("entries").forEach(e -> assertEquals("answer", e.path("kind").asText(), e.toString()));
        // Only the copy asked for DNSSEC records says so.
        final ImmutableSet.Builder<String> flags = ImmutableSet.builder();

        cache.path("entries").forEach(e -> flags.add(e.path("flags").toString()));
        assertEquals(ImmutableSet.of("[]", "[\"DNSSEC\"]"), flags.build());
    }

    @Test
    public void refusesWhatIsNotARefreshOfSomethingCachedTest() throws Exception {
        assertEquals(404, post("/cache/refresh", JSON, "{\"name\": \"never.example.com\"}").statusCode(),
                "not in the cache");
        assertEquals(0L, upstream_.count("never.example.com"), "asks no one");
        assertEquals(415, post("/cache/refresh", "text/plain", "{\"name\": \"example.com\"}").statusCode(),
                "a form or a simple request can't send JSON");
        assertEquals(415, post("/cache/refresh", "not a media type", "{}").statusCode());
        assertEquals(400, post("/cache/refresh", JSON, "not json").statusCode());
        assertEquals(400, post("/cache/refresh", JSON, "{\"type\": \"A\"}").statusCode(), "no name");
        assertEquals(400, post("/cache/refresh", JSON, "{\"name\": \"example.com\", \"type\": \"FOOBAR\"}")
                .statusCode());
        final HttpResponse<String> notPost = get("/cache/refresh");
        assertEquals(405, notPost.statusCode(), "only POST");
        final Optional<String> allow = notPost.headers().firstValue(HttpHeaders.ALLOW);
        assertEquals(Optional.of("POST"), allow);
    }

    private List<String> ask(
            final byte[] query) throws Exception {
        final DnsResponse response = udp(query);
        try {
            assertEquals(TestDns.NOERROR, response.code().intValue());
            return ImmutableList.copyOf(TestDns.answers(response));
        } finally {
            response.release();
        }
    }

}
