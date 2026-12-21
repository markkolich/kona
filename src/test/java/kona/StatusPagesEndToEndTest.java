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
import com.google.common.net.HttpHeaders;
import com.kolich.buildversion.BuildVersion;
import io.netty.channel.epoll.Epoll;
import kona.engine.metrics.RateMeter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pages: one HTML page for every path outside the API, on which the Vue front end draws the
 * overview, the live queries, the hosts file, the configuration and diagnostics from the JSON API.
 */
public final class StatusPagesEndToEndTest extends AbstractEndToEndTest {

    /**
     * Where {@code vite build} writes its manifest; absent when the front end build was skipped.
     */
    private static final String VITE_MANIFEST = "src/main/webapp/static/app/manifest.json";

    private static final Pattern MODULE_SCRIPT =
            Pattern.compile("<script type=\"module\" src=\"(/kona/static/app/assets/[^\"]+\\.js)\">");
    private static final Pattern STYLESHEET =
            Pattern.compile("<link rel=\"stylesheet\" href=\"(/kona/static/app/assets/[^\"]+\\.css)\">");

    public StatusPagesEndToEndTest() {
        super("kona-test.conf");
    }

    @Test
    public void everyPathOutsideTheApiGetsTheIndexPageTest() throws Exception {
        for (final String path : ImmutableList.of("/", "/queries", "/hosts", "/config", "/diagnostics", "/foobar")) {
            final HttpResponse<String> page = getPage(path);
            assertEquals(200, page.statusCode(), path);
            assertTrue(page.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse("").startsWith("text/html"), path);
            assertTrue(page.body().contains("<title>Kona DNS</title>"), path);
            assertTrue(page.body().contains("<div id=\"app\" data-context-path=\"/kona\""), path);
            assertTrue(page.body().contains("data-build-number=\"" + BuildVersion.getInstance().getBuildNumber()
                    + "\""), path);
        }

        assertFalse(get("/foobar").body().contains("id=\"app\""), "the API isn't the page");
        assertEquals(404, getPage("/static/foobar.js").statusCode());
    }

    @Test
    public void theIndexPageLoadsTheBuiltFrontEndTest() throws Exception {
        final String page = getPage("/").body();
        if (!Files.exists(Paths.get(VITE_MANIFEST))) {
            assertTrue(page.contains("The front end has not been built"), page);
            return;
        }

        final Matcher script = MODULE_SCRIPT.matcher(page);
        assertTrue(script.find(), page);
        final String scriptPath = script.group(1).substring("/kona".length());
        final HttpResponse<String> bundle = getPage(scriptPath);
        assertEquals(200, bundle.statusCode());
        assertTrue(bundle.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse("").contains("javascript"));
        final Matcher stylesheet = STYLESHEET.matcher(page);

        assertTrue(stylesheet.find(), page);
        final String stylesheetPath = stylesheet.group(1).substring("/kona".length());
        assertEquals(200, getPage(stylesheetPath).statusCode());
    }

    @Test
    public void tailsQueriesAfterTheNewestSeenTest() throws Exception {
        udp(TestDns.query(1, "foobar.home.foobar", TestDns.A)).release();
        final JsonNode first = getJson("/queries");
        final long newest = first.path("newest").asLong();
        assertTrue(newest >= 1L);
        final JsonNode query = first.path("queries").get(first.path("queries").size() - 1);
        assertEquals(newest, query.path("seq").asLong(), "oldest first, the newest last");
        assertEquals("foobar.home.foobar", query.path("name").asText());
        assertEquals("A", query.path("type").asText());
        assertEquals("hosts", query.path("outcome").asText());
        assertEquals("hosts file", query.path("outcomeLabel").asText());
        assertEquals("localhost", query.path("clientName").asText(), "the client's name from the hosts file");
        assertEquals("UDP", query.path("transport").asText());
        assertTrue(query.path("time").asText().matches("\\d\\d:\\d\\d:\\d\\d"));

        assertEquals(0, getJson("/queries?after=" + newest).path("queries").size(), "nothing new");
        udp(TestDns.query(2, "laptop.home.foobar", TestDns.A)).release();
        udp(TestDns.query(3, "ads.example.com", TestDns.A)).release();
        final JsonNode next = getJson("/queries?after=" + newest);
        assertEquals(2, next.path("queries").size());
        assertEquals("ads.example.com", next.path("queries").get(1).path("name").asText());
        assertEquals(newest + 2, next.path("newest").asLong());
        assertEquals(1, getJson("/queries?after=0&limit=1").path("queries").size(), "the newest, at most limit");
    }

    /**
     * On Linux (the DNS server, or a container: see CLAUDE.md) the sockets run on epoll.
     */
    @Test
    public void usesEpollWhereItIsAvailableTest() throws Exception {
        final String transport = getJson("/status").path("transport").asText();
        assertEquals(Epoll.isAvailable() ? "epoll (recvmmsg, sendmmsg)" : "nio", transport);
    }

    @Test
    public void everyOtherPageServesItsViewAsJsonTest() throws Exception {
        udp(TestDns.query(10, "ads.example.com", TestDns.A)).release();
        final JsonNode overview = getJson("/overview");
        final ImmutableList.Builder<String> tiles = ImmutableList.builder();
        overview.path("tiles").forEach(tile -> tiles.add(text(tile, "label")));
        assertEquals(ImmutableList.of("Queries, last minute", "Answered here", "Blocked", "Upstream"), tiles.build());
        assertEquals("ads.example.com", overview.path("recent").get(0).path("name").asText(), "newest first");
        assertEquals("ads.example.com", overview.path("topBlocked").get(0).path("name").asText());
        assertTrue(overview.path("topClients").get(0).path("count").asLong() >= 1L);
        // The 24-hour chart: three lines of 96 points, and the blocked query counted.
        final JsonNode day = overview.path("day");

        assertEquals(96, day.path("here").asText().split(" ").length);
        assertEquals(96, day.path("blocked").asText().split(" ").length);
        assertTrue(day.path("totalBlocked").asLong() >= 1L, day.toString());
        assertEquals(288, day.path("chart").path("width").asInt());

        // Clients: every client answered, and each one's page.
        final JsonNode clients = getJson("/clients");
        final JsonNode client = clients.path("clients").get(0);
        assertEquals("127.0.0.1", client.path("address").asText());
        assertEquals(96, client.path("day").path("here").asText().split(" ").length);
        final JsonNode page = getJson("/clients/127.0.0.1");
        assertEquals("127.0.0.1", page.path("address").asText());
        assertEquals("ads.example.com", page.path("topBlocked").get(0).path("name").asText());
        assertEquals("", page.path("day").path("latency").asText(), "upstream latency is the overview's");

        final HttpResponse<String> missing = get("/clients/192.0.2.250");
        assertEquals(404, missing.statusCode());
        assertEquals("{\"error\":\"No queries from 192.0.2.250 since Kona started\"}", missing.body());
        assertEquals("application/json;charset=utf-8",
                missing.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""));

        final HttpResponse<String> live = get("/rate");
        assertEquals("application/json;charset=utf-8",
                live.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""));
        // The meter's own record, not wrapped in another.
        final JsonNode rate = MAPPER.readTree(live.body());
        assertEquals(ImmutableList.of("second", "here", "upstream", "blocked"),
                ImmutableList.copyOf(rate.fieldNames()));
        assertEquals(RateMeter.LIVE_SECONDS, rate.path("here").size());
        assertEquals(RateMeter.LIVE_SECONDS, rate.path("upstream").size());
        assertEquals(RateMeter.LIVE_SECONDS, rate.path("blocked").size());
        assertTrue(rate.path("second").isNumber());

        final JsonNode hosts = getJson("/hosts");
        assertTrue(hosts.path("file").asText().endsWith(".txt"));
        assertTrue(hosts.toString().contains("\"Blocked names\""));

        final JsonNode config = getJson("/config");
        assertTrue(config.toString().contains("\"kona.rules.domain-needed\""));
        assertTrue(config.toString().contains("\"source\":\"default\""));
        assertFalse(config.toString().contains("\"dnsmasq\""), "only in application.conf");

        final JsonNode diagnostics = getJson("/diagnostics");
        assertEquals(1, diagnostics.path("upstreams").size());
        assertTrue(diagnostics.path("server").size() > 0);
        assertTrue(diagnostics.path("cache").size() > 0);
    }

    @Test
    public void looksNamesUpWithoutAskingAnyoneTest() throws Exception {
        assertEquals("hosts", getJson("/lookup?name=Foobar.home.foobar").path("outcome").asText());
        assertEquals("192.168.77.10", getJson("/lookup?name=foobar.home.foobar").path("answers").get(0).asText());
        assertEquals("blocked", getJson("/lookup?name=ads.example.com&type=aaaa").path("outcome").asText());
        assertEquals("local", getJson("/lookup?name=nothere.home.foobar").path("outcome").asText());
        final JsonNode forwarded = getJson("/lookup?name=lookup.example.com&type=HTTPS");
        assertEquals("forwarded", forwarded.path("outcome").asText());
        assertEquals("HTTPS", forwarded.path("type").asText());
        assertTrue(forwarded.path("detail").asText().contains("127.0.0.1"), "names the upstream");
        assertEquals(0L, upstream_.queries().size(), "asked no one");
        final HttpResponse<String> nameless = get("/lookup");
        assertEquals(400, nameless.statusCode());
        assertEquals("{\"error\":\"Give a name to look up, e.g. ?name=example.com\"}", nameless.body());
        assertEquals(400, get("/lookup?name=example.com&type=FOOBAR").statusCode());
    }

    @Test
    public void servesStaticFilesTest() throws Exception {
        final HttpResponse<String> robots = getPage("/static/robots.txt");
        assertEquals(200, robots.statusCode());
        assertEquals("public,max-age=3600", robots.headers().firstValue(HttpHeaders.CACHE_CONTROL).orElse(""));
        final HttpResponse<String> directory = getPage("/static/");
        assertTrue(directory.statusCode() >= 400, "directory: " + directory.statusCode());
        final HttpResponse<String> outside = getPage("/static/%2e%2e/templates/index.ftl");

        assertTrue(outside.statusCode() >= 400, "outside: " + outside.statusCode());
        assertFalse(outside.body().contains("<#--"));
    }

    /**
     * A page that points a name of its own at Kona's address (DNS rebinding) still sends that name,
     * and Kona refuses it, the pages and the API alike. Raw HTTP, since the JDK's client can't set
     * {@code Host}.
     */
    @Test
    public void refusesARequestAddressedToAnotherHostTest() throws Exception {
        for (final String path : ImmutableList.of("/kona/api/v1/queries", "/kona/")) {
            final String response = rawGet(path, "foobar.example");
            assertTrue(response.startsWith("HTTP/1.1 403"), response);
            assertTrue(response.endsWith("{\"error\":\"Invalid Host\"}"), response);
            // Nothing of what's allowed or where that's set.
            assertFalse(response.contains("allowed-hosts"), response);
        }

        final String allowed = rawGet("/kona/api/v1/status", "localhost");
        assertTrue(allowed.startsWith("HTTP/1.1 200"), allowed);
    }

    private String rawGet(
            final String path,
            final String host) throws IOException {
        final URI api = URI.create(apiBaseUri_);
        try (Socket socket = new Socket(api.getHost(), api.getPort())) {
            socket.setSoTimeout(3_000);
            final OutputStream out = socket.getOutputStream();
            final String request = "GET " + path + " HTTP/1.1\r\n"
                    + HttpHeaders.HOST + ": " + host + ":" + api.getPort() + "\r\n"
                    + HttpHeaders.AUTHORIZATION + ": " + AUTHORIZATION + "\r\n"
                    + HttpHeaders.CONNECTION + ": close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            final InputStream in = socket.getInputStream();
            final byte[] response = in.readAllBytes();

            return new String(response, StandardCharsets.UTF_8);
        }
    }

}
