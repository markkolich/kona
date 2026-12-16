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

import com.google.common.collect.ImmutableList;
import com.google.common.net.InetAddresses;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.socket.DatagramPacket;
import io.netty.handler.codec.dns.DatagramDnsResponseDecoder;
import io.netty.handler.codec.dns.DnsPtrRecord;
import io.netty.handler.codec.dns.DnsRawRecord;
import io.netty.handler.codec.dns.DnsRecord;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsResponse;
import io.netty.handler.codec.dns.DnsSection;

import java.io.ByteArrayOutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * DNS messages for the tests, built and read independently of Kona's own code: queries are
 * written byte by byte here, and answers are read with Netty's response decoder, which Kona never
 * uses.
 */
public final class TestDns {

    public static final int A = 1;
    public static final int NS = 2;
    public static final int CNAME = 5;
    public static final int SOA = 6;
    public static final int PTR = 12;
    public static final int MX = 15;
    public static final int TXT = 16;
    public static final int AAAA = 28;
    public static final int OPT = 41;
    public static final int HTTPS = 65;
    public static final int AXFR = 252;

    public static final int NOERROR = 0;
    public static final int FORMERR = 1;
    public static final int SERVFAIL = 2;
    public static final int NXDOMAIN = 3;
    public static final int NOTIMP = 4;
    public static final int REFUSED = 5;

    private static final InetSocketAddress SOMEWHERE = new InetSocketAddress("127.0.0.1", 53);

    private TestDns() {
    }

    /**
     * A UDP socket for a test to ask from, on a port the system picks, of 127.0.0.1, where Kona and
     * the fake upstream servers listen: never of every address. macOS will give a socket of every
     * address a port that a socket of 127.0.0.1 already has, and an answer to that port then goes to
     * the other socket (Kona itself, say), so the test never hears it.
     */
    public static DatagramSocket loopbackSocket() throws SocketException {
        return new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
    }

    /**
     * A standard query with RD set and no EDNS.
     */
    public static byte[] query(
            final int id,
            final String name,
            final int type) {
        return queryWith(id, 0, 1, name, type, 1, null, false);
    }

    /**
     * A standard query with an EDNS OPT record offering {@code udpPayload} bytes.
     */
    public static byte[] ednsQuery(
            final int id,
            final String name,
            final int type,
            final int udpPayload,
            final boolean dnssecOk) {
        return queryWith(id, 0, 1, name, type, 1, udpPayload, dnssecOk);
    }

    /**
     * Any query: {@code opcode}, {@code questions} copies of the question, the class, and an OPT
     * record if {@code udpPayload} isn't null.
     */
    public static byte[] queryWith(
            final int id,
            final int opcode,
            final int questions,
            final String name,
            final int type,
            final int dnsClass,
            final Integer udpPayload,
            final boolean dnssecOk) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeShort(out, id);
        writeShort(out, (opcode << 11) | 0x0100);
        writeShort(out, questions);
        writeShort(out, 0);
        writeShort(out, 0);
        writeShort(out, udpPayload == null ? 0 : 1);
        for (int i = 0; i < questions; i++) {
            out.writeBytes(name(name));
            writeShort(out, type);
            writeShort(out, dnsClass);
        }

        if (udpPayload != null) {
            out.write(0);
            writeShort(out, OPT);
            writeShort(out, udpPayload);
            writeShort(out, 0);
            writeShort(out, dnssecOk ? 0x8000 : 0);
            writeShort(out, 0);
        }

        return out.toByteArray();
    }

    public static byte[] name(
            final String name) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!name.isEmpty() && !".".equals(name)) {
            for (final String label : name.split("\\.")) {
                final byte[] bytes = label.getBytes(StandardCharsets.US_ASCII);
                out.write(bytes.length);
                out.writeBytes(bytes);
            }
        }

        out.write(0);
        return out.toByteArray();
    }

    /**
     * Reads an answer with Netty's decoder. Release it when done.
     */
    public static DnsResponse decode(
            final byte[] bytes) {
        final EmbeddedChannel channel = new EmbeddedChannel(new DatagramDnsResponseDecoder());
        channel.writeInbound(new DatagramPacket(Unpooled.wrappedBuffer(bytes), SOMEWHERE, SOMEWHERE));
        final DnsResponse response = channel.readInbound();
        channel.finishAndReleaseAll();

        return response;
    }

    /**
     * The answer section's records, briefly: addresses for A and AAAA, the target for PTR, the
     * type otherwise.
     */
    public static List<String> answers(
            final DnsResponse response) {
        final ImmutableList.Builder<String> answers = ImmutableList.builder();
        for (int i = 0; i < response.count(DnsSection.ANSWER); i++) {
            final DnsRecord record = response.recordAt(DnsSection.ANSWER, i);
            if (record instanceof DnsPtrRecord ptr) {
                answers.add("PTR " + ptr.hostname());
            } else if (record instanceof DnsRawRecord raw && (record.type() == DnsRecordType.A
                    || record.type() == DnsRecordType.AAAA)) {
                answers.add(InetAddresses.toAddrString(address(ByteBufUtil.getBytes(raw.content()))));
            } else {
                final DnsRecordType type = record.type();
                answers.add(type.name());
            }
        }

        return answers.build();
    }

    public static DnsRecord answer(
            final DnsResponse response,
            final int index) {
        return response.recordAt(DnsSection.ANSWER, index);
    }

    public static boolean hasOpt(
            final DnsResponse response) {
        for (int i = 0; i < response.count(DnsSection.ADDITIONAL); i++) {
            if (response.recordAt(DnsSection.ADDITIONAL, i).type() == DnsRecordType.OPT) {
                return true;
            }
        }

        return false;
    }

    /**
     * The question's name as the answer spells it, without the trailing dot.
     */
    public static String questionName(
            final DnsResponse response) {
        final String name = response.recordAt(DnsSection.QUESTION).name();
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }

    /**
     * The ID of a raw message.
     */
    public static int id(
            final byte[] message) {
        return ByteBuffer.wrap(message).getShort(0) & 0xFFFF;
    }

    private static InetAddress address(
            final byte[] bytes) {
        try {
            return InetAddress.getByAddress(bytes);
        } catch (final UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeShort(
            final ByteArrayOutputStream out,
            final int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

}
