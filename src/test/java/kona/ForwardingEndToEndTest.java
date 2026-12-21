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
import com.google.common.collect.Sets;
import io.netty.handler.codec.dns.DnsResponse;
import io.netty.handler.codec.dns.DnsSection;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Everything the hosts file doesn't answer goes upstream, and its answers come back as they were
 * sent, cached for their TTLs; answers pointing public names at private addresses don't.
 */
public final class ForwardingEndToEndTest extends AbstractEndToEndTest {

    public ForwardingEndToEndTest() {
        super("kona-test.conf");
    }

    @Test
    public void relaysUpstreamsAnswerWithTheClientsIdAndSpellingTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.10"), FakeAnswers.ipv4(300, "192.0.2.11")),
                ImmutableList.of())));
        final DnsResponse response = udp(TestDns.query(0xBEEF, "WWW.Relay.Example.COM", TestDns.A));
        try {
            assertEquals(0xBEEF, response.id());
            assertEquals("WWW.Relay.Example.COM", TestDns.questionName(response));
            assertEquals(ImmutableList.of("192.0.2.10", "192.0.2.11"), TestDns.answers(response));
            assertFalse(response.isAuthoritativeAnswer());
        } finally {
            response.release();
        }

        // Asked in lower case, with an ID of Kona's own.
        final List<FakeUpstream.Query> asked = upstream_.queries();
        assertEquals(1, asked.size());
        assertEquals("www.relay.example.com", asked.get(0).name());
        final JsonNode logged = lastQuery();
        assertEquals("forwarded", logged.path("outcome").asText());
        assertEquals("www.relay.example.com", logged.path("name").asText());
        assertEquals("192.0.2.10", logged.path("answers").get(0).asText());
        assertEquals("127.0.0.1", logged.path("upstream").asText());
    }

    @Test
    public void cachesAnswersAndCountsTheirTtlsDownTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(100, "192.0.2.20")), ImmutableList.of())));
        udp(TestDns.query(1, "cached.example.com", TestDns.A)).release();
        Thread.sleep(1_100L);
        final DnsResponse again = udp(TestDns.query(2, "Cached.Example.com", TestDns.A));
        try {
            assertEquals(2, again.id());
            assertEquals("Cached.Example.com", TestDns.questionName(again));
            assertEquals(ImmutableList.of("192.0.2.20"), TestDns.answers(again));
            assertTrue(TestDns.answer(again, 0).timeToLive() < 100L, "counted down");
            assertFalse(TestDns.hasOpt(again), "no OPT record for a client that sent none");
        } finally {
            again.release();
        }

        assertEquals(1L, upstream_.count("cached.example.com"));
        assertTrue(upstream_.queries().get(0).edns(), "upstream is asked with EDNS all the same");
        assertEquals("cached", lastQuery().path("outcome").asText());
        // An EDNS query gets the same cached answer, with an OPT record of Kona's.
        final DnsResponse edns = udp(TestDns.ednsQuery(3, "cached.example.com", TestDns.A, 1232, false));
        try {
            assertTrue(TestDns.hasOpt(edns));
            assertEquals(ImmutableList.of("192.0.2.20"), TestDns.answers(edns));
        } finally {
            edns.release();
        }

        assertEquals(1L, upstream_.count("cached.example.com"));
    }

    @Test
    public void cachesNotFoundForItsSoasNegativeTtlTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NXDOMAIN, false,
                ImmutableList.of(), ImmutableList.of(FakeAnswers.soa(3600, 60)))));
        for (int i = 0; i < 3; i++) {
            final DnsResponse response = udp(TestDns.query(10 + i, "missing.example.com", TestDns.A));
            try {
                assertEquals(TestDns.NXDOMAIN, response.code().intValue());
                // The SOA, its names compressed against the question, arrives intact.
                assertEquals(1, response.count(DnsSection.AUTHORITY));
            } finally {
                response.release();
            }
        }

        assertEquals(1L, upstream_.count("missing.example.com"));
    }

    @Test
    public void asksUpstreamOnceForTheSameQuestionAskedAtOnceTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.later(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.30")), ImmutableList.of()), 300L));
        final Set<Integer> ids = Sets.newConcurrentHashSet();
        try (DatagramSocket socket = TestDns.loopbackSocket()) {
            socket.setSoTimeout(3_000);
            for (int id = 100; id < 103; id++) {
                final byte[] query = TestDns.query(id, "busy.example.com", TestDns.A);
                socket.send(new DatagramPacket(query, query.length, dnsUdp_));
            }

            for (int i = 0; i < 3; i++) {
                final DatagramPacket packet = new DatagramPacket(new byte[512], 512);
                socket.receive(packet);
                ids.add(TestDns.id(packet.getData()));
            }
        }

        assertEquals(Set.of(100, 101, 102), ids, "each with its own ID");
        assertEquals(1L, upstream_.count("busy.example.com"));
    }

    @Test
    public void dropsAnswersPointingPublicNamesAtPrivateAddressesTest() throws Exception {
        upstream_.setBehavior(q -> {
            final String address = q.name().startsWith("blocked") ? "0.0.0.0" : "192.168.77.200";
            return FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                    ImmutableList.of(FakeAnswers.ipv4(300, address)), ImmutableList.of()));
        });
        final DnsResponse rebind = udp(TestDns.query(20, "evil.example.com", TestDns.A));
        try {
            assertEquals(TestDns.NOERROR, rebind.code().intValue());
            assertEquals(ImmutableList.of(), TestDns.answers(rebind), "as dnsmasq's stop-dns-rebind");
        } finally {
            rebind.release();
        }

        assertEquals("rebind", lastQuery().path("outcome").asText());

        // NextDNS blocks names by answering 0.0.0.0: blocked upstream.
        final DnsResponse blocked = udp(TestDns.query(21, "blocked.example.com", TestDns.A));
        try {
            assertEquals(ImmutableList.of(), TestDns.answers(blocked));
        } finally {
            blocked.release();
        }

        assertEquals("blocked-upstream", lastQuery().path("outcome").asText());
        // Kept: asked again, it's blocked without asking upstream.
        final DnsResponse again = udp(TestDns.query(23, "blocked.example.com", TestDns.A));
        try {
            assertEquals(TestDns.NOERROR, again.code().intValue());
            assertEquals(ImmutableList.of(), TestDns.answers(again));
        } finally {
            again.release();
        }

        assertEquals("blocked-upstream", lastQuery().path("outcome").asText());
        assertEquals(1L, upstream_.count("blocked.example.com"));

        // Unless the name is in a rebind-ok domain.
        final DnsResponse allowed = udp(TestDns.query(22, "nas.rebind-ok.foobar", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.168.77.200"), TestDns.answers(allowed));
        } finally {
            allowed.release();
        }
    }

    @Test
    public void asksAgainOverTcpWhenTheAnswerIsTruncatedTest() throws Exception {
        upstream_.setBehavior(q -> {
            final List<byte[]> answers = q.tcp() ? ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.40"))
                    : ImmutableList.of();
            return FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, !q.tcp(), answers,
                    ImmutableList.of()));
        });
        final DnsResponse response = udp(TestDns.query(30, "big.example.com", TestDns.A));
        try {
            assertEquals(ImmutableList.of("192.0.2.40"), TestDns.answers(response));
            assertFalse(response.isTruncated());
        } finally {
            response.release();
        }

        final List<FakeUpstream.Query> asked = upstream_.queries();
        assertEquals(2, asked.size());
        assertFalse(asked.get(0).tcp());
        assertTrue(asked.get(1).tcp());
    }

    @Test
    public void truncatesAnswersTooBigForTheClientTest() throws Exception {
        final ImmutableList.Builder<byte[]> many = ImmutableList.builder();
        for (int i = 0; i < 40; i++) {
            many.add(FakeAnswers.txt(300, "a long text record to make the answer bigger than 512 bytes " + i));
        }

        final List<byte[]> records = many.build();
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false, records,
                ImmutableList.of())));
        final DnsResponse udp = udp(TestDns.query(40, "txt.example.com", TestDns.TXT));
        try {
            assertTrue(udp.isTruncated(), "no EDNS: 512 bytes at most");
            assertEquals(0, TestDns.answers(udp).size());
        } finally {
            udp.release();
        }

        // The client asks again over TCP, and gets it all, from the cache.
        final DnsResponse tcp = tcp(TestDns.query(41, "txt.example.com", TestDns.TXT));
        try {
            assertFalse(tcp.isTruncated());
            assertEquals(40, TestDns.answers(tcp).size());
        } finally {
            tcp.release();
        }

        assertEquals(1L, upstream_.count("txt.example.com"));
    }

    @Test
    public void sendsNoMoreThanTheFlagDaySizeOverUdpWhateverTheClientClaimsTest() throws Exception {
        final ImmutableList.Builder<byte[]> many = ImmutableList.builder();
        for (int i = 0; i < 30; i++) {
            many.add(FakeAnswers.txt(300, "a long text record to make the answer bigger than 1232 bytes " + i));
        }

        final List<byte[]> records = many.build();
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false, records,
                ImmutableList.of())));
        // A client (or a forged source) claiming room for 64 KB gets 1232 bytes at most: no use
        // for amplification.
        final byte[] udp = udpRaw(TestDns.ednsQuery(42, "big.example.com", TestDns.TXT, 65_535, false));
        assertTrue(udp.length <= 1232, udp.length + " bytes");
        final DnsResponse truncated = TestDns.decode(udp);

        try {
            assertTrue(truncated.isTruncated());
            assertEquals(0, TestDns.answers(truncated).size());
        } finally {
            truncated.release();
        }

        final DnsResponse tcp = tcp(TestDns.ednsQuery(43, "big.example.com", TestDns.TXT, 65_535, false));
        try {
            assertFalse(tcp.isTruncated());
            assertEquals(30, TestDns.answers(tcp).size());
        } finally {
            tcp.release();
        }
    }

    @Test
    public void passesTheDnssecOkBitUpstreamWithAnOptRecordOfItsOwnTest() throws Exception {
        final AtomicInteger seen = new AtomicInteger();
        upstream_.setBehavior(q -> {
            if (q.edns() && q.dnssecOk()) {
                seen.incrementAndGet();
            }

            return FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                    ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.50")), ImmutableList.of()));
        });
        final DnsResponse response = udp(TestDns.ednsQuery(50, "signed.example.com", TestDns.A, 4096, true));
        try {
            assertTrue(TestDns.hasOpt(response));
            assertEquals(ImmutableList.of("192.0.2.50"), TestDns.answers(response));
        } finally {
            response.release();
        }

        assertEquals(1, seen.get());
    }

    @Test
    public void answersOverTcpTooTest() throws Exception {
        upstream_.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv6(300, "2001:db8::60")), ImmutableList.of())));
        final DnsResponse response = tcp(TestDns.query(60, "tcp.example.com", TestDns.AAAA));
        try {
            assertEquals(60, response.id());
            assertEquals(ImmutableList.of("2001:db8::60"), TestDns.answers(response));
        } finally {
            response.release();
        }

        assertEquals("TCP", lastQuery().path("transport").asText());
    }

}
