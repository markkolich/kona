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
import io.netty.handler.codec.dns.DnsResponse;
import io.netty.handler.codec.dns.DnsSection;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two upstream servers, every question to both at once (dnsmasq's all-servers): the first good
 * answer wins, a bad one only if nothing better comes, and SERVFAIL if neither answers in time.
 * Answers that didn't come from the server asked, or don't match the question, are ignored.
 */
public final class UpstreamFailuresEndToEndTest extends AbstractEndToEndTest {

    public UpstreamFailuresEndToEndTest() {
        super("kona-test.conf");
    }

    @Override
    protected int upstreams() {
        return 2;
    }

    @Test
    public void timesEveryServerThoughAnotherAnswersFirstTest() throws Exception {
        final long answered = awaitSecondServers("answered", 0L);
        final long failed = awaitSecondServers("failed", 0L);
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.81")), ImmutableList.of())));
        second().setBehavior(q -> FakeUpstream.Reply.later(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.82")), ImmutableList.of()), 300L));
        final long start = System.nanoTime();
        final DnsResponse response = udp(TestDns.query(81, "timed.example.com", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.0.2.81"), TestDns.answers(response));
        } finally {
            response.release();
        }

        assertTrue(System.nanoTime() - start < 300_000_000L, "not held up by the slower server");
        // The slower server's answer isn't used, but it's still timed when it comes.
        assertEquals(answered + 1L, awaitSecondServers("answered", answered + 1L));

        // One that doesn't answer at all has failed once the time is up, though the other answered.
        second().setBehavior(q -> FakeUpstream.Reply.none());
        udp(TestDns.query(82, "untimed.example.com", TestDns.A)).release();
        assertEquals(failed + 1L, awaitSecondServers("failed", failed + 1L));
        assertEquals(answered + 1L, awaitSecondServers("answered", 0L));
    }

    @Test
    public void asksEveryServerAndTakesTheFirstAnswerTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.none());
        second().setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.70")), ImmutableList.of())));
        final DnsResponse response = udp(TestDns.query(70, "either.example.com", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.0.2.70"), TestDns.answers(response));
        } finally {
            response.release();
        }

        // The server that didn't answer may not have read its copy yet.
        assertEquals(1L, upstream_.awaitCount("either.example.com", 1L));
        assertEquals(1L, second().count("either.example.com"));
    }

    @Test
    public void prefersAGoodAnswerToAQuickFailureTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.SERVFAIL, false,
                ImmutableList.of(), ImmutableList.of())));
        second().setBehavior(q -> FakeUpstream.Reply.later(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.71")), ImmutableList.of()), 200L));
        final DnsResponse response = udp(TestDns.query(71, "flaky.example.com", TestDns.A));
        try {
            assertEquals(TestDns.NOERROR, response.code().intValue());
            assertEquals(ImmutableList.of("192.0.2.71"), TestDns.answers(response));
        } finally {
            response.release();
        }
    }

    @Test
    public void answersServfailWhenNoServerAnswersInTimeTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.none());
        second().setBehavior(q -> FakeUpstream.Reply.none());
        final long start = System.nanoTime();
        final DnsResponse response = udp(TestDns.query(72, "silent.example.com", TestDns.A));
        try {
            assertEquals(TestDns.SERVFAIL, response.code().intValue());
        } finally {
            response.release();
        }

        assertTrue(System.nanoTime() - start >= 900_000_000L, "after upstream.timeout (1s)");
        assertEquals("failed", lastQuery().path("outcome").asText());
        // Not cached: the next one asks again.
        udp(TestDns.query(73, "silent.example.com", TestDns.A)).release();
        assertEquals(2L, upstream_.count("silent.example.com"));
    }

    @Test
    public void servesAnExpiredAnswerWhenNoServerAnswersTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(1, "192.0.2.75")), ImmutableList.of())));
        second().setBehavior(q -> FakeUpstream.Reply.none());
        udp(TestDns.query(75, "gone.example.com", TestDns.A)).release();
        // Its 1 s TTL runs out, and then neither server answers.
        Thread.sleep(1_100L);
        upstream_.setBehavior(q -> FakeUpstream.Reply.none());
        final DnsResponse response = udp(TestDns.query(76, "gone.example.com", TestDns.A));

        try {
            assertEquals(TestDns.NOERROR, response.code().intValue());
            assertEquals(ImmutableList.of("192.0.2.75"), TestDns.answers(response));
            assertEquals(30L, response.recordAt(DnsSection.ANSWER, 0).timeToLive());
        } finally {
            response.release();
        }

        assertEquals("stale", lastQuery().path("outcome").asText());
        assertEquals(2L, upstream_.count("gone.example.com"));
    }

    @Test
    public void ignoresForgedAndMismatchedAnswersTest() throws Exception {
        second().setBehavior(q -> FakeUpstream.Reply.none());
        upstream_.setBehavior(q -> {
            try {
                // A forgery with the right ID from another port, and an answer from the server
                // itself to a different question, before the real answer.
                final byte[] good = FakeAnswers.answer(q, TestDns.NOERROR, false,
                        ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.72")), ImmutableList.of());
                final byte[] forged = FakeAnswers.answer(q, TestDns.NOERROR, false,
                        ImmutableList.of(FakeAnswers.ipv4(300, "203.0.113.66")), ImmutableList.of());
                FakeUpstream.forge(forged, q.from());
                final byte[] otherQuestion = Arrays.copyOf(forged, forged.length);
                // The question's first label, "real", becomes "fake".
                otherQuestion[13] = 'f';
                otherQuestion[14] = 'a';
                otherQuestion[15] = 'k';
                otherQuestion[16] = 'e';
                upstream_.sendFromServer(otherQuestion, q.from());

                return FakeUpstream.Reply.later(good, 100L);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        final DnsResponse response = udp(TestDns.query(74, "real.example.com", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.0.2.72"), TestDns.answers(response));
        } finally {
            response.release();
        }

        final String rejected = getJson("/diagnostics").path("upstreams").get(0).path("rejected").asText();
        assertEquals("1", rejected, "the mismatched answer from the server; the forgery never reached it");
    }

    private FakeUpstream second() {
        return upstreams_.get(1);
    }

    /**
     * The overview's count for the second server, "answered" or "failed", in the last 24 hours, once
     * it reaches {@code expected} or 3 s have passed.
     */
    private long awaitSecondServers(
            final String count,
            final long expected) throws Exception {
        final long deadline = System.nanoTime() + 3_000_000_000L;
        long value = secondServers(count);
        while (value < expected && System.nanoTime() < deadline) {
            Thread.sleep(20L);
            value = secondServers(count);
        }

        return value;
    }

    private long secondServers(
            final String count) throws Exception {
        final JsonNode server = getJson("/overview").path("upstreams").path("servers").get(1);
        final String value = text(server, count);

        return Long.parseLong(value.replace(",", ""));
    }

}
