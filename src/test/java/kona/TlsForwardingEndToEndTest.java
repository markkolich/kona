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

package kona;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Maps;
import io.netty.handler.codec.dns.DnsResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With {@code kona.upstream.tls-name}, every question goes to every upstream over TLS, on one
 * connection to each kept open, the name sent as SNI. The test JVM trusts the fake servers'
 * certificate through {@code javax.net.ssl.trustStore}, the same default trust Kona uses for real.
 */
public final class TlsForwardingEndToEndTest extends AbstractEndToEndTest {

    /* package */ static final String TLS_NAME = "dns.foobar";

    public TlsForwardingEndToEndTest() {
        super("kona-test.conf");
    }

    @Override
    protected int upstreams() {
        return 2;
    }

    @Override
    protected SSLContext upstreamTls() throws Exception {
        return FakeUpstream.tls("upstream-tls.p12");
    }

    @Override
    protected Map<String, String> systemProperties() {
        return tlsProperties(TLS_NAME);
    }

    /**
     * Kona's TLS name, and the test trust store holding the fake servers' certificate.
     */
    /* package */ static Map<String, String> tlsProperties(
            final String tlsName) {
        final Map<String, String> properties = Maps.newHashMap();
        properties.put("kona.upstream.tls-name", tlsName);
        properties.put("javax.net.ssl.trustStore", "src/test/resources/upstream-truststore.p12");
        properties.put("javax.net.ssl.trustStorePassword", "foobar");
        properties.put("javax.net.ssl.trustStoreType", "PKCS12");

        return properties;
    }

    @BeforeEach
    public void answerAsUsual() {
        for (final FakeUpstream upstream : upstreams_) {
            upstream.setCloseAfterReply(false);
            upstream.setBehavior(q -> FakeUpstream.Reply.now(answer(q, "192.0.2.1")));
        }
    }

    @Test
    public void asksOverTlsWithTheNameAsSniTest() throws Exception {
        assertEquals(ImmutableList.of("192.0.2.1"), ask("tls.example.com"));
        for (final FakeUpstream upstream : upstreams_) {
            assertEquals(1L, upstream.awaitCount("tls.example.com", 1L));
            assertTrue(upstream.queries().stream().allMatch(FakeUpstream.Query::tcp));
            assertTrue(upstream.serverNames().stream().allMatch(TLS_NAME::equals), upstream.serverNames()::toString);
        }
    }

    @Test
    public void keepsOneConnectionForManyQuestionsTest() throws Exception {
        // Until both connections are up, so neither handshake is counted below: a question waiting
        // on a connection still being set up is sent once it's up (only to time that server, when the
        // other has answered first), and a server has heard one once its connection is up.
        for (int i = 0; i < 10 && upstreams_.stream().anyMatch(u -> u.queries().isEmpty()); i++) {
            ask("warm-" + i + ".example.com");
        }

        upstreams_.forEach(FakeUpstream::clear);
        for (int i = 0; i < 5; i++) {
            assertEquals(ImmutableList.of("192.0.2.1"), ask("many-" + i + ".example.com"));
        }

        // Only these: a warm-up question may reach the slower server after the clear.
        for (final FakeUpstream upstream : upstreams_) {
            assertEquals(5L, upstream.awaitCount(q -> q.name().startsWith("many-"), 5L));
            assertEquals(0, upstream.handshakes(), "no new connection");
        }
    }

    @Test
    public void connectsAgainAfterTheServerClosesTest() throws Exception {
        // Only one server answers, so its answer to the second question has to come over a new
        // connection (or the first one, asked again).
        second().setBehavior(q -> FakeUpstream.Reply.none());
        upstream_.setCloseAfterReply(true);
        assertEquals(ImmutableList.of("192.0.2.1"), ask("first.example.com"));
        assertEquals(ImmutableList.of("192.0.2.1"), ask("second.example.com"));
        assertTrue(upstream_.handshakes() >= 1, "connected again");
    }

    /**
     * A server may close an idle connection just as a question goes out on it: the question is
     * asked again, once, on a new connection.
     */
    @Test
    public void asksAgainWhenTheConnectionClosesBeforeTheAnswerTest() throws Exception {
        // Only the first server answers, so the answer has to be its own, asked again on a new
        // connection. (With both answering, the other's could come first: it would still be asked
        // again, to time it, but the test couldn't tell whose answer it got.)
        second().setBehavior(q -> FakeUpstream.Reply.none());
        // A connection that has answered before.
        ask("used.example.com");
        final AtomicBoolean closed = new AtomicBoolean();
        upstream_.setBehavior(q -> "dropped.example.com".equals(q.name()) && closed.compareAndSet(false, true)
                ? FakeUpstream.Reply.closeConnection()
                : FakeUpstream.Reply.now(answer(q, "192.0.2.2")));
        assertEquals(ImmutableList.of("192.0.2.2"), ask("dropped.example.com"));
        assertEquals(2L, upstream_.count("dropped.example.com"));
    }

    /**
     * When one server answers first, the other's answer is still waited for, to time it, up to the
     * timeout (1 s); one that comes after that, its question given up, is dropped quietly, not
     * counted as one that didn't match.
     */
    @Test
    public void dropsALateAnswerQuietlyTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.later(answer(q, "192.0.2.3"), 1_300L));
        second().setBehavior(q -> FakeUpstream.Reply.now(answer(q, "192.0.2.4")));
        final long rejectedBefore = rejected(0);
        assertEquals(ImmutableList.of("192.0.2.4"), ask("race.example.com"));
        Thread.sleep(1_600L);

        // The connection still works, and the late answer wasn't taken for a stray one.
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(answer(q, "192.0.2.5")));
        second().setBehavior(q -> FakeUpstream.Reply.none());
        assertEquals(ImmutableList.of("192.0.2.5"), ask("after-race.example.com"));
        assertEquals(rejectedBefore, rejected(0));
    }

    @Test
    public void showsTlsOnThePagesTest() throws Exception {
        ask("pages.example.com");
        final JsonNode status = getJson("/status");
        assertEquals(TLS_NAME, status.path("upstreamTlsName").asText());

        final JsonNode upstream = getJson("/diagnostics").path("upstreams").get(0);
        assertTrue(upstream.path("server").asText().endsWith(" over TLS (" + TLS_NAME + ")"),
                upstream.path("server").asText());
        assertTrue(upstream.path("connections").asText().endsWith("(0 failed)"),
                upstream.path("connections").asText());
        assertFalse(upstream.path("connections").asText().startsWith("0 "), "a connection was set up");

        boolean shown = false;
        for (final JsonNode section : getJson("/config").path("sections")) {
            for (final JsonNode setting : section.path("settings")) {
                if ("kona.upstream.tls-name".equals(text(setting, "key"))) {
                    assertEquals(TLS_NAME, setting.path("value").asText());
                    shown = true;
                }
            }
        }

        assertTrue(shown, "kona.upstream.tls-name on the config page");
    }

    private FakeUpstream second() {
        return upstreams_.get(1);
    }

    private List<String> ask(
            final String name) throws Exception {
        final DnsResponse response = udp(TestDns.query(7, name, TestDns.A));
        try {
            assertEquals(TestDns.NOERROR, response.code().intValue(), name);
            return ImmutableList.copyOf(TestDns.answers(response));
        } finally {
            response.release();
        }
    }

    private long rejected(
            final int upstream) throws Exception {
        final JsonNode server = getJson("/diagnostics").path("upstreams").get(upstream);
        final String count = text(server, "rejected");

        return Long.parseLong(count.replace(",", ""));
    }

    private static byte[] answer(
            final FakeUpstream.Query query,
            final String address) {
        return FakeAnswers.answer(query, TestDns.NOERROR, false, ImmutableList.of(FakeAnswers.ipv4(300, address)),
                ImmutableList.of());
    }

}
