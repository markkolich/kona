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

package kona.engine.dns;

import javax.annotation.Nullable;

/**
 * DNS's wire format, read and written in place: names, compressed or not, and the big-endian 16
 * and 32-bit numbers of headers and records. Reading a name checks every length, and follows
 * compression pointers only backwards, which also rules out loops; the numbers' callers check
 * their bounds.
 */
/* package */ final class WireFormat {

    private static final int MAX_LABEL = 63;
    private static final int MAX_NAME = 255;
    private static final int POINTER = 0xC0;
    private static final int POINTER_OFFSET_MASK = 0x3FFF;
    private static final int MAX_POINTERS = 64;
    private static final int BYTE = 0xFF;
    private static final long UNSIGNED_INT = 0xFFFF_FFFFL;

    private static final char FIRST_PRINTABLE = 0x21;
    private static final char LAST_PRINTABLE = 0x7E;

    private WireFormat() {
    }

    /**
     * Reads the name at {@code offset}, following compression pointers, into {@code name} (lower
     * case, labels joined with dots, odd bytes escaped as {@code \ddd}) if it isn't null.
     *
     * <p>Returns where the name ends in place, i.e. after its first pointer or its terminating
     * zero.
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

    /**
     * {@code name} in wire format, or null if it isn't printable ASCII in labels of 1 to 63.
     */
    @Nullable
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

    /* package */ static int unsignedShort(
            final byte[] bytes,
            final int offset) {
        return (bytes[offset] & BYTE) << 8 | (bytes[offset + 1] & BYTE);
    }

    /* package */ static long unsignedInt(
            final byte[] bytes,
            final int offset) {
        return ((long) unsignedShort(bytes, offset) << 16 | unsignedShort(bytes, offset + 2)) & UNSIGNED_INT;
    }

    /* package */ static void writeShort(
            final byte[] bytes,
            final int offset,
            final int value) {
        bytes[offset] = (byte) (value >>> 8);
        bytes[offset + 1] = (byte) value;
    }

    /* package */ static void writeInt(
            final byte[] bytes,
            final int offset,
            final long value) {
        bytes[offset] = (byte) (value >>> 24);
        bytes[offset + 1] = (byte) (value >>> 16);
        bytes[offset + 2] = (byte) (value >>> 8);
        bytes[offset + 3] = (byte) value;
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

}
