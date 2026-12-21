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

import com.google.common.net.InetAddresses;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Upstream answers for the tests, built byte by byte as {@link FakeUpstream} sends them: each
 * record's owner a compression pointer to the question's name, as real servers send them, so they
 * don't test Kona against its own encoding.
 */
public final class FakeAnswers {

    private FakeAnswers() {
    }

    /**
     * An answer to {@code query}: its ID and question, QR, RD and RA, the response code, TC if
     * {@code truncated}, then the records (each built for an owner of the question, by pointer), and
     * an OPT record if the query had one.
     */
    public static byte[] answer(
            final FakeUpstream.Query query,
            final int rcode,
            final boolean truncated,
            final List<byte[]> answers,
            final List<byte[]> authority) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final int questionEnd = questionEnd(query.raw());
        out.write(query.raw()[0]);
        out.write(query.raw()[1]);
        out.write(0x81 | (truncated ? 0x02 : 0));
        out.write(0x80 | rcode);
        writeShort(out, 1);
        writeShort(out, answers.size());
        writeShort(out, authority.size());
        writeShort(out, query.edns() ? 1 : 0);
        out.write(query.raw(), 12, questionEnd - 12);
        answers.forEach(out::writeBytes);

        authority.forEach(out::writeBytes);
        if (query.edns()) {
            out.write(0);
            writeShort(out, TestDns.OPT);
            writeShort(out, 1232);
            writeInt(out, 0);
            writeShort(out, 0);
        }

        return out.toByteArray();
    }

    /**
     * An A record for the question's name.
     */
    public static byte[] ipv4(
            final long ttl,
            final String address) {
        return record(TestDns.A, ttl, InetAddresses.forString(address).getAddress());
    }

    public static byte[] ipv6(
            final long ttl,
            final String address) {
        return record(TestDns.AAAA, ttl, InetAddresses.forString(address).getAddress());
    }

    public static byte[] txt(
            final long ttl,
            final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        final byte[] rdata = new byte[bytes.length + 1];
        rdata[0] = (byte) bytes.length;
        System.arraycopy(bytes, 0, rdata, 1, bytes.length);

        return record(TestDns.TXT, ttl, rdata);
    }

    /**
     * An SOA for the authority section of a negative answer, its names compressed to point at the
     * question (so relaying it intact needs its bytes kept as they are).
     */
    public static byte[] soa(
            final long ttl,
            final long minimum) {
        final ByteArrayOutputStream rdata = new ByteArrayOutputStream();
        writeShort(rdata, 0xC00C);
        writeShort(rdata, 0xC00C);
        writeInt(rdata, 2_026_112_901L);
        writeInt(rdata, 7_200L);
        writeInt(rdata, 3_600L);
        writeInt(rdata, 1_209_600L);
        writeInt(rdata, minimum);

        return record(TestDns.SOA, ttl, rdata.toByteArray());
    }

    private static byte[] record(
            final int type,
            final long ttl,
            final byte[] rdata) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Owner: a pointer to the question's name, at offset 12.
        writeShort(out, 0xC00C);
        writeShort(out, type);
        writeShort(out, 1);
        writeInt(out, ttl);
        writeShort(out, rdata.length);
        out.writeBytes(rdata);

        return out.toByteArray();
    }

    private static int questionEnd(
            final byte[] raw) {
        int position = 12;
        while (raw[position] != 0) {
            position += 1 + raw[position];
        }

        return position + 5;
    }

    private static void writeShort(
            final ByteArrayOutputStream out,
            final int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeInt(
            final ByteArrayOutputStream out,
            final long value) {
        writeShort(out, (int) (value >>> 16));
        writeShort(out, (int) value);
    }

}
