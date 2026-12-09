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
import com.google.common.net.InetAddresses;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.LongUnaryOperator;

/**
 * A DNS message as it arrived, read in place: what Kona needs from an upstream server's answer to
 * check it, cache it, show it and relay it, without decoding and re-encoding it. Re-encoding would
 * have to understand every record type, since names inside records (an SOA's, say) may be
 * compressed to point anywhere in the message; relaying the bytes as they came, with only the ID
 * and the TTLs changed in place, never breaks a record Kona doesn't know.
 *
 * <p>Everything is bounds checked, since answers come from the network: {@link #parse} throws
 * {@link DnsWireException} for anything it can't walk. Compression pointers may only point
 * backwards, which also rules out loops.
 *
 * <p>Immutable: the methods that change something return a changed copy.
 */
public final class Message {

    public static final int HEADER_LENGTH = 12;

    /**
     * The largest answer a client that didn't send an EDNS OPT record accepts over UDP (RFC 1035).
     */
    public static final int MAX_UDP_WITHOUT_EDNS = 512;

    /**
     * The largest answer Kona sends over UDP, whatever larger size a client's EDNS record claims:
     * DNS Flag Day 2020's 1232 bytes, which fits any path's MTU unfragmented (BIND's and Unbound's
     * default too). Anything bigger is truncated, and the client asks again over TCP. A source
     * address is easy to forge over UDP, so this also bounds how much bigger than a query an answer
     * can be (amplification), and keeps answers out of IP fragments, which are easier to forge.
     */
    public static final int MAX_UDP_PAYLOAD = 1232;

    public static final int SECTION_ANSWER = 1;
    public static final int SECTION_AUTHORITY = 2;
    public static final int SECTION_ADDITIONAL = 3;

    private static final int FLAGS_OFFSET = 2;
    private static final int QDCOUNT_OFFSET = 4;
    private static final int ANCOUNT_OFFSET = 6;
    private static final int NSCOUNT_OFFSET = 8;
    private static final int ARCOUNT_OFFSET = 10;

    private static final int FLAG_QR = 0x8000;
    private static final int FLAG_TC = 0x0200;
    private static final int RCODE_MASK = 0x000F;
    private static final int OPCODE_SHIFT = 11;
    private static final int OPCODE_MASK = 0xF;

    private static final int FIXED_RECORD_LENGTH = 10;
    /**
     * An OPT record with no options: its owner, the root (one zero byte), then the fixed part.
     */
    private static final int BARE_OPT_LENGTH = 1 + FIXED_RECORD_LENGTH;
    /**
     * The DO bit, in an OPT record's TTL; the TTL's top byte is the extended RCODE.
     */
    private static final long OPT_DO_BIT = 0x8000L;
    private static final int EXTENDED_RCODE_SHIFT = 24;
    private static final int QUESTION_FIXED_LENGTH = 4;
    private static final int MAX_LABEL = 63;
    private static final int MAX_NAME = 255;
    private static final int POINTER = 0xC0;
    private static final int POINTER_OFFSET_MASK = 0x3FFF;
    private static final int MAX_POINTERS = 64;
    private static final int BYTE = 0xFF;
    private static final int SHORT = 0xFFFF;
    private static final long UNSIGNED_INT = 0xFFFF_FFFFL;

    private static final int IPV4_LENGTH = 4;
    private static final int IPV6_LENGTH = 16;
    /**
     * An SOA's RDATA ends with five 32-bit numbers, the last of which is the negative caching TTL.
     */
    private static final int SOA_NUMBERS_LENGTH = 20;
    private static final int SOA_MIN_LENGTH = 2 + SOA_NUMBERS_LENGTH;

    private static final char FIRST_PRINTABLE = 0x21;
    private static final char LAST_PRINTABLE = 0x7E;

    private final byte[] bytes_;
    private final Question question_;
    private final List<Record> records_;

    /**
     * The one question.
     *
     * @param name lower case, without the trailing dot; empty for the root
     * @param type its record type, e.g. 1 for A
     * @param dnsClass its class, 1 for IN
     * @param nameOffset where its name starts (always {@link #HEADER_LENGTH})
     * @param end where the question ends, i.e. where the first record starts
     */
    public record Question(
            String name,
            int type,
            int dnsClass,
            int nameOffset,
            int end) {

    }

    /**
     * One resource record.
     *
     * @param section {@link #SECTION_ANSWER}, {@link #SECTION_AUTHORITY} or
     *     {@link #SECTION_ADDITIONAL}
     * @param type its type, e.g. 5 for CNAME, 41 for EDNS's OPT
     * @param dnsClass its class (an OPT's is the sender's UDP payload size)
     * @param ttl its TTL in seconds
     * @param ttlOffset where its TTL is, to change it in place
     * @param rdataOffset where its data starts
     * @param rdataLength how long its data is
     */
    public record Record(
            int section,
            int type,
            int dnsClass,
            long ttl,
            int ttlOffset,
            int rdataOffset,
            int rdataLength) {

    }

    private Message(
            final byte[] bytes,
            final Question question,
            final List<Record> records) {
        bytes_ = bytes;
        question_ = question;
        records_ = records;
    }

    /**
     * Reads a message with exactly one question, as every answer to one of Kona's queries has.
     */
    public static Message parse(
            final byte[] bytes) throws DnsWireException {
        if (bytes.length < HEADER_LENGTH) {
            throw new DnsWireException("Shorter than a DNS header: " + bytes.length + " bytes");
        }
        if (unsignedShort(bytes, QDCOUNT_OFFSET) != 1) {
            throw new DnsWireException("Not one question: " + unsignedShort(bytes, QDCOUNT_OFFSET));
        }
        final StringBuilder name = new StringBuilder();
        final int nameEnd = readName(bytes, HEADER_LENGTH, name);
        if (nameEnd + QUESTION_FIXED_LENGTH > bytes.length) {
            throw new DnsWireException("Truncated question");
        }
        final Question question = new Question(name.toString(), unsignedShort(bytes, nameEnd),
                unsignedShort(bytes, nameEnd + 2), HEADER_LENGTH, nameEnd + QUESTION_FIXED_LENGTH);

        final ImmutableList.Builder<Record> records = ImmutableList.builder();
        int offset = question.end();
        final int[] counts = {unsignedShort(bytes, ANCOUNT_OFFSET), unsignedShort(bytes, NSCOUNT_OFFSET),
                unsignedShort(bytes, ARCOUNT_OFFSET)};
        for (int section = 0; section < counts.length; section++) {
            for (int i = 0; i < counts[section]; i++) {
                offset = readName(bytes, offset, null);
                if (offset + FIXED_RECORD_LENGTH > bytes.length) {
                    throw new DnsWireException("Truncated record");
                }
                final int rdataLength = unsignedShort(bytes, offset + 8);
                final int rdataOffset = offset + FIXED_RECORD_LENGTH;
                if (rdataOffset + rdataLength > bytes.length) {
                    throw new DnsWireException("Record data past the end of the message");
                }
                records.add(new Record(section + 1, unsignedShort(bytes, offset), unsignedShort(bytes, offset + 2),
                        unsignedInt(bytes, offset + 4), offset + 4, rdataOffset, rdataLength));
                offset = rdataOffset + rdataLength;
            }
        }
        return new Message(bytes, question, records.build());
    }

    public int id() {
        return unsignedShort(bytes_, 0);
    }

    public boolean isResponse() {
        return (flags() & FLAG_QR) != 0;
    }

    public int opcode() {
        return (flags() >> OPCODE_SHIFT) & OPCODE_MASK;
    }

    public boolean isTruncated() {
        return (flags() & FLAG_TC) != 0;
    }

    /**
     * The header's response code: 0 NOERROR, 2 SERVFAIL, 3 NXDOMAIN, 5 REFUSED, ...
     */
    public int rcode() {
        return flags() & RCODE_MASK;
    }

    public Question question() {
        return question_;
    }

    public List<Record> records() {
        return records_;
    }

    public int length() {
        return bytes_.length;
    }

    public byte[] toBytes() {
        return bytes_.clone();
    }

    public int answerCount() {
        return (int) records_.stream().filter(r -> r.section() == SECTION_ANSWER).count();
    }

    /**
     * Every A and AAAA address in the answer section, in order.
     */
    public List<InetAddress> addresses() {
        final ImmutableList.Builder<InetAddress> addresses = ImmutableList.builder();
        for (final Record record : records_) {
            if (record.section() == SECTION_ANSWER) {
                final InetAddress address = address(record);
                if (address != null) {
                    addresses.add(address);
                }
            }
        }
        return addresses.build();
    }

    /**
     * The answers, briefly, for the query log: an address for A and AAAA, the target for CNAME
     * and PTR, else the type's name. At most {@code max}.
     */
    public List<String> summaries(
            final int max) {
        final ImmutableList.Builder<String> summaries = ImmutableList.builder();
        int added = 0;
        for (final Record record : records_) {
            if (record.section() != SECTION_ANSWER || added == max) {
                continue;
            }
            summaries.add(summary(record));
            added++;
        }
        return summaries.build();
    }

    /**
     * Whether it has EDNS's OPT record.
     */
    public boolean hasOpt() {
        return records_.stream().anyMatch(r -> r.type() == RecordTypes.OPT);
    }

    /**
     * The lowest TTL of any record but EDNS's OPT, which has none, or empty for no records.
     */
    public OptionalLong minTtl() {
        return records_.stream()
                .filter(r -> r.type() != RecordTypes.OPT)
                .mapToLong(Record::ttl)
                .min();
    }

    /**
     * How long a negative answer (NXDOMAIN, or no records of the type asked for) may be cached:
     * the lower of its SOA's TTL and the SOA's own minimum (RFC 2308 5). Empty without an SOA, in
     * which case it shouldn't be cached at all.
     */
    public OptionalLong negativeTtl() {
        for (final Record record : records_) {
            if (record.section() == SECTION_AUTHORITY && record.type() == RecordTypes.SOA
                    && record.rdataLength() >= SOA_MIN_LENGTH) {
                final long minimum = unsignedInt(bytes_, record.rdataOffset() + record.rdataLength() - 4);
                return OptionalLong.of(Math.min(record.ttl(), minimum));
            }
        }
        return OptionalLong.empty();
    }

    /**
     * A copy with a different ID.
     */
    public Message withId(
            final int id) {
        final byte[] copy = bytes_.clone();
        copy[0] = (byte) (id >>> 8);
        copy[1] = (byte) id;
        return new Message(copy, question_, records_);
    }

    /**
     * A copy with every record's TTL but OPT's changed by {@code ttl}, given the old one.
     */
    public Message withTtls(
            final LongUnaryOperator ttl) {
        final byte[] copy = bytes_.clone();
        final ImmutableList.Builder<Record> records = ImmutableList.builderWithExpectedSize(records_.size());
        for (final Record record : records_) {
            if (record.type() == RecordTypes.OPT) {
                records.add(record);
                continue;
            }
            final long changed = Math.max(0L, Math.min(UNSIGNED_INT, ttl.applyAsLong(record.ttl())));
            writeInt(copy, record.ttlOffset(), changed);
            records.add(new Record(record.section(), record.type(), record.dnsClass(), changed, record.ttlOffset(),
                    record.rdataOffset(), record.rdataLength()));
        }
        return new Message(copy, question_, records.build());
    }

    /**
     * A copy without EDNS's OPT record, which says what its sender's EDNS is, not what the answer
     * is: this message if it has none. Null if the record can't be taken out cleanly: it isn't the
     * last one (a name in a record after it could point at one that would move), there's more than
     * one, its owner isn't the root, or it carries an extended RCODE, which only it can say.
     */
    public Message withoutOpt() {
        final List<Record> opts = records_.stream().filter(r -> r.type() == RecordTypes.OPT).toList();
        if (opts.isEmpty()) {
            return this;
        }
        final Record opt = opts.get(0);
        // Its owner, the root, is one byte, then its type and class come before its TTL.
        final int start = opt.ttlOffset() - 1 - 2 - 2;
        if (opts.size() > 1 || opt.section() != SECTION_ADDITIONAL || records_.getLast() != opt
                || opt.rdataOffset() + opt.rdataLength() != bytes_.length || start < question_.end()
                || bytes_[start] != 0 || opt.ttl() >>> EXTENDED_RCODE_SHIFT != 0) {
            return null;
        }
        final byte[] copy = Arrays.copyOf(bytes_, start);
        writeShort(copy, ARCOUNT_OFFSET, unsignedShort(copy, ARCOUNT_OFFSET) - 1);
        return new Message(copy, question_, records_.subList(0, records_.size() - 1));
    }

    /**
     * A copy with an OPT record of no options added at the end: {@code udpPayload} as the largest
     * UDP answer its sender accepts, and the DO bit if {@code dnssecOk}. Unchanged if the
     * additional section is full.
     */
    public Message withOpt(
            final int udpPayload,
            final boolean dnssecOk) {
        final int additional = unsignedShort(bytes_, ARCOUNT_OFFSET);
        if (additional == SHORT) {
            return this;
        }
        final int at = bytes_.length;
        final long ttl = dnssecOk ? OPT_DO_BIT : 0L;
        final byte[] copy = Arrays.copyOf(bytes_, at + BARE_OPT_LENGTH);
        // The root as its owner (the zero byte already there), its type, the payload size as its
        // class, its TTL, and no data.
        writeShort(copy, at + 1, RecordTypes.OPT);
        writeShort(copy, at + 3, udpPayload);
        writeInt(copy, at + 5, ttl);
        writeShort(copy, ARCOUNT_OFFSET, additional + 1);
        final List<Record> records = ImmutableList.<Record>builderWithExpectedSize(records_.size() + 1)
                .addAll(records_)
                .add(new Record(SECTION_ADDITIONAL, RecordTypes.OPT, udpPayload, ttl, at + 5, at + BARE_OPT_LENGTH, 0))
                .build();
        return new Message(copy, question_, records);
    }

    /**
     * A copy whose question spells its name as {@code name} does: the same name in another case
     * (answers to a cached or shared query echo each client's own spelling). Unchanged if the
     * spellings aren't the same length.
     */
    public Message withQuestionName(
            final String name) {
        final byte[] encoded = encodeName(name);
        final int length = question_.end() - QUESTION_FIXED_LENGTH - question_.nameOffset();
        if (encoded == null || encoded.length != length) {
            return this;
        }
        final byte[] copy = bytes_.clone();
        System.arraycopy(encoded, 0, copy, question_.nameOffset(), encoded.length);
        return new Message(copy, question_, records_);
    }

    /**
     * This message if it fits in {@code maxLength} bytes, else just its header and question with
     * TC set, which tells the client to ask again over TCP (RFC 1035 4.2.1).
     */
    public Message truncatedTo(
            final int maxLength) {
        if (bytes_.length <= maxLength) {
            return this;
        }
        final byte[] truncated = new byte[question_.end()];
        System.arraycopy(bytes_, 0, truncated, 0, truncated.length);
        truncated[FLAGS_OFFSET] = (byte) (truncated[FLAGS_OFFSET] | (FLAG_TC >>> 8));
        for (final int count : new int[] {ANCOUNT_OFFSET, NSCOUNT_OFFSET, ARCOUNT_OFFSET}) {
            truncated[count] = 0;
            truncated[count + 1] = 0;
        }
        return new Message(truncated, question_, ImmutableList.of());
    }

    private int flags() {
        return unsignedShort(bytes_, FLAGS_OFFSET);
    }

    private InetAddress address(
            final Record record) {
        final boolean a = record.type() == RecordTypes.A && record.rdataLength() == IPV4_LENGTH;
        final boolean aaaa = record.type() == RecordTypes.AAAA && record.rdataLength() == IPV6_LENGTH;
        if (!a && !aaaa) {
            return null;
        }
        final byte[] address = new byte[record.rdataLength()];
        System.arraycopy(bytes_, record.rdataOffset(), address, 0, address.length);
        try {
            return InetAddress.getByAddress(address);
        } catch (final UnknownHostException e) {
            return null;
        }
    }

    private String summary(
            final Record record) {
        final InetAddress address = address(record);
        if (address != null) {
            return InetAddresses.toAddrString(address);
        }
        if (record.type() == RecordTypes.CNAME || record.type() == RecordTypes.PTR) {
            final StringBuilder target = new StringBuilder();
            try {
                readName(bytes_, record.rdataOffset(), target);
                return RecordTypes.name(record.type()) + " " + target;
            } catch (final DnsWireException e) {
                return RecordTypes.name(record.type());
            }
        }
        return RecordTypes.name(record.type());
    }

    /**
     * Reads the name at {@code offset}, following compression pointers, into {@code name} (lower
     * case, labels joined with dots, odd bytes escaped as {@code \ddd}) if it isn't null.
     *
     * @return where the name ends in place, i.e. after its first pointer or its terminating zero
     */
    /* package */ static int readName(
            final byte[] bytes,
            final int offset,
            final StringBuilder name) throws DnsWireException {
        int position = offset;
        int end = -1;
        int pointers = 0;
        int length = 0;
        while (true) {
            if (position >= bytes.length) {
                throw new DnsWireException("Name runs past the end of the message");
            }
            final int label = bytes[position] & BYTE;
            if ((label & POINTER) == POINTER) {
                if (position + 1 >= bytes.length) {
                    throw new DnsWireException("Truncated compression pointer");
                }
                final int target = unsignedShort(bytes, position) & POINTER_OFFSET_MASK;
                // Only backwards, which also means no loops.
                if (target >= position || ++pointers > MAX_POINTERS) {
                    throw new DnsWireException("Compression pointer doesn't point backwards");
                }
                if (end < 0) {
                    end = position + 2;
                }
                position = target;
                continue;
            }
            if (label > MAX_LABEL) {
                throw new DnsWireException("Unsupported label type: " + label);
            }
            if (label == 0) {
                return end < 0 ? position + 1 : end;
            }
            if (position + 1 + label > bytes.length) {
                throw new DnsWireException("Label runs past the end of the message");
            }
            length += label + 1;
            // Plus the terminating zero.
            if (length + 1 > MAX_NAME) {
                throw new DnsWireException("Name longer than " + MAX_NAME + " bytes");
            }
            if (name != null) {
                if (!name.isEmpty()) {
                    name.append('.');
                }
                appendLabel(bytes, position + 1, label, name);
            }
            position += 1 + label;
        }
    }

    private static void appendLabel(
            final byte[] bytes,
            final int offset,
            final int length,
            final StringBuilder name) {
        for (int i = offset; i < offset + length; i++) {
            final char c = (char) (bytes[i] & BYTE);
            if (c >= 'A' && c <= 'Z') {
                name.append((char) (c + ('a' - 'A')));
            } else if (c < FIRST_PRINTABLE || c > LAST_PRINTABLE || c == '.' || c == '\\') {
                name.append('\\').append(String.format("%03d", (int) c));
            } else {
                name.append(c);
            }
        }
    }

    /**
     * {@code name} in wire format, or null if it isn't printable ASCII in labels of 1 to 63.
     */
    /* package */ static byte[] encodeName(
            final String name) {
        final String trimmed = name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
        if (trimmed.isEmpty()) {
            return new byte[] {0};
        }
        final String[] labels = trimmed.split("\\.", -1);
        final byte[] encoded = new byte[trimmed.length() + 2];
        int position = 0;
        for (final String label : labels) {
            if (label.isEmpty() || label.length() > MAX_LABEL) {
                return null;
            }
            encoded[position++] = (byte) label.length();
            for (int i = 0; i < label.length(); i++) {
                final char c = label.charAt(i);
                if (c < FIRST_PRINTABLE || c > LAST_PRINTABLE) {
                    return null;
                }
                encoded[position++] = (byte) c;
            }
        }
        encoded[position] = 0;
        return encoded.length > MAX_NAME ? null : encoded;
    }

    private static int unsignedShort(
            final byte[] bytes,
            final int offset) {
        return ((bytes[offset] & BYTE) << 8 | (bytes[offset + 1] & BYTE)) & SHORT;
    }

    private static long unsignedInt(
            final byte[] bytes,
            final int offset) {
        return ((long) unsignedShort(bytes, offset) << 16 | unsignedShort(bytes, offset + 2)) & UNSIGNED_INT;
    }

    private static void writeShort(
            final byte[] bytes,
            final int offset,
            final int value) {
        bytes[offset] = (byte) (value >>> 8);
        bytes[offset + 1] = (byte) value;
    }

    private static void writeInt(
            final byte[] bytes,
            final int offset,
            final long value) {
        bytes[offset] = (byte) (value >>> 24);
        bytes[offset + 1] = (byte) (value >>> 16);
        bytes[offset + 2] = (byte) (value >>> 8);
        bytes[offset + 3] = (byte) value;
    }

}
