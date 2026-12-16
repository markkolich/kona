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

package kona.engine.dns;

import com.google.common.collect.ImmutableList;
import kona.FakeAnswers;
import kona.FakeUpstream;
import kona.TestDns;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class MessageTest {

    @Test
    public void readsAnAnswerInPlaceTest() throws Exception {
        final byte[] bytes = FakeAnswers.answer(query("Www.Example.com", TestDns.A), TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.1"), FakeAnswers.ipv6(60, "2001:db8::1")),
                ImmutableList.of());
        final Message message = Message.parse(bytes);
        assertEquals(0x4242, message.id());
        assertTrue(message.isResponse());
        assertFalse(message.isTruncated());
        assertEquals(TestDns.NOERROR, message.rcode());
        assertEquals("www.example.com", message.question().name(), "lower cased");
        assertEquals(TestDns.A, message.question().type());
        assertEquals(2, message.answerCount());
        assertEquals(ImmutableList.of("192.0.2.1", "2001:db8::1"), message.summaries(8));
        assertEquals(60L, message.minTtl().getAsLong());
        assertEquals(ImmutableList.of("192.0.2.1"), message.summaries(1));
    }

    @Test
    public void changesTheIdTtlsAndSpellingInACopyTest() throws Exception {
        final byte[] bytes = FakeAnswers.answer(query("www.example.com", TestDns.A), TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.1")), ImmutableList.of());
        final Message message = Message.parse(bytes);
        final Message changed = message.withId(7).withTtls(ttl -> ttl - 100).withQuestionName("WWW.example.COM");
        final Message reread = Message.parse(changed.toBytes());
        assertEquals(7, reread.id());
        assertEquals(200L, reread.minTtl().getAsLong());
        assertEquals("WWW", new String(changed.toBytes(), 13, 3, StandardCharsets.US_ASCII));
        assertEquals(0x4242, message.id(), "the original unchanged");
        assertArrayEquals(bytes, message.toBytes());
        assertSame(message, message.withQuestionName("another.example.com"), "a different name isn't a spelling");
        final byte[] negativeTtls = message.withTtls(ttl -> -5).toBytes();
        assertEquals(0L, Message.parse(negativeTtls).minTtl().getAsLong());
    }

    @Test
    public void truncatesToHeaderAndQuestionTest() throws Exception {
        final byte[] bytes = FakeAnswers.answer(query("www.example.com", TestDns.A), TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.1")), ImmutableList.of());
        final Message message = Message.parse(bytes);
        assertSame(message, message.truncatedTo(bytes.length));
        final byte[] truncatedBytes = message.truncatedTo(bytes.length - 1).toBytes();
        final Message truncated = Message.parse(truncatedBytes);
        assertTrue(truncated.isTruncated());
        assertEquals(0, truncated.records().size());
        assertEquals("www.example.com", truncated.question().name());
    }

    @Test
    public void takesItsOptRecordOutAndPutsOneInTest() throws Exception {
        final FakeUpstream.Query edns = new FakeUpstream.Query("www.example.com", TestDns.A, 0x4242, false, true, false,
                TestDns.query(0x4242, "www.example.com", TestDns.A), new InetSocketAddress("127.0.0.1", 53));
        final byte[] bytes = FakeAnswers.answer(edns, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.1")), ImmutableList.of());
        final Message message = Message.parse(bytes);
        assertTrue(message.hasOpt());

        final Message bare = message.withoutOpt();
        assertFalse(bare.hasOpt());
        assertEquals(bytes.length - 11, bare.length());
        final Message reread = Message.parse(bare.toBytes());
        assertEquals(1, reread.records().size(), "the additional count down by one");
        assertEquals(ImmutableList.of("192.0.2.1"), reread.summaries(8));
        assertSame(bare, bare.withoutOpt(), "none to take out");

        // Put back as it was, and with the DO bit.
        assertArrayEquals(bytes, bare.withOpt(1232, false).toBytes());
        final byte[] withDnssecOk = bare.withOpt(1232, true).toBytes();
        final Message dnssecOk = Message.parse(withDnssecOk);
        final Message.Record opt = dnssecOk.records().getLast();
        assertEquals(TestDns.OPT, opt.type());
        assertEquals(Message.SECTION_ADDITIONAL, opt.section());
        assertEquals(1232, opt.dnsClass());
        assertEquals(0x8000L, opt.ttl());
        assertEquals(opt, bare.withOpt(1232, true).records().getLast(), "the copy's records, as parsed");
    }

    @Test
    public void leavesInAnOptRecordItCantTakeOutCleanlyTest() throws Exception {
        final FakeUpstream.Query edns = new FakeUpstream.Query("www.example.com", TestDns.A, 0x4242, false, true, false,
                TestDns.query(0x4242, "www.example.com", TestDns.A), new InetSocketAddress("127.0.0.1", 53));
        final byte[] bytes = FakeAnswers.answer(edns, TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.1")), ImmutableList.of());

        // Another record after it, whose name could point into what would move.
        final byte[] after = FakeAnswers.ipv4(300, "192.0.2.2");
        final byte[] notLast = Arrays.copyOf(bytes, bytes.length + after.length);
        System.arraycopy(after, 0, notLast, bytes.length, after.length);
        notLast[11] = 2;
        assertNull(Message.parse(notLast).withoutOpt());

        // An extended RCODE, the top byte of its TTL, which only it can carry.
        final byte[] extended = bytes.clone();
        extended[bytes.length - 11 + 5] = 1;
        assertNull(Message.parse(extended).withoutOpt());
    }

    @Test
    public void readsTheNegativeTtlFromTheSoaTest() throws Exception {
        final Message message = Message.parse(FakeAnswers.answer(query("missing.example.com", TestDns.A),
                TestDns.NXDOMAIN, false, ImmutableList.of(), ImmutableList.of(FakeAnswers.soa(3600, 60))));
        assertEquals(TestDns.NXDOMAIN, message.rcode());
        assertEquals(60L, message.negativeTtl().getAsLong(), "the lower of its TTL and its minimum");
        final Message noSoa = Message.parse(FakeAnswers.answer(query("missing.example.com", TestDns.A),
                TestDns.NXDOMAIN, false, ImmutableList.of(), ImmutableList.of()));
        assertTrue(noSoa.negativeTtl().isEmpty());
    }

    @Test
    public void refusesWhatItCantWalkTest() {
        final byte[] good = FakeAnswers.answer(query("www.example.com", TestDns.A), TestDns.NOERROR, false,
                ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.1")), ImmutableList.of());
        for (int length = 0; length < good.length; length++) {
            final byte[] cut = Arrays.copyOf(good, length);
            assertThrows(DnsWireException.class, () -> Message.parse(cut), "cut at " + length);
        }

        // A compression pointer that points forwards (here, at itself) could loop.
        final byte[] loop = good.clone();
        final int owner = loop.length - 16;
        loop[owner] = (byte) 0xC0;
        loop[owner + 1] = (byte) owner;
        assertThrows(DnsWireException.class, () -> Message.parse(loop));
        // Two questions.
        final byte[] two = good.clone();
        two[5] = 2;

        assertThrows(DnsWireException.class, () -> Message.parse(two));
    }

    @Test
    public void encodesNamesForTheWireTest() {
        assertArrayEquals(TestDns.name("www.example.com"), WireFormat.encodeName("www.example.com."));
        assertArrayEquals(new byte[] {0}, WireFormat.encodeName(""));
        assertEquals(null, WireFormat.encodeName("bad..name"));
        assertEquals(null, WireFormat.encodeName("sp ace.example.com"));
    }

    private static FakeUpstream.Query query(
            final String name,
            final int type) {
        final byte[] raw = TestDns.query(0x4242, name, type);
        return new FakeUpstream.Query(name, type, 0x4242, false, false, false, raw,
                new InetSocketAddress("127.0.0.1", 53));
    }

}
