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

import com.google.common.net.InetAddresses;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.net.UnknownHostException;

import static kona.engine.dns.WireFormat.readName;

/**
 * What a {@link Message.Record}'s data says, read from the message's bytes: an A or AAAA record's
 * address, and each record briefly, for the query log.
 */
/* package */ final class RecordData {

    private static final int IPV4_LENGTH = 4;
    private static final int IPV6_LENGTH = 16;

    private RecordData() {
    }

    /**
     * The address of {@code record}, an A or AAAA record of the right length in {@code bytes};
     * null for any other.
     */
    @Nullable
    /* package */ static InetAddress address(
            final byte[] bytes,
            final Message.Record record) {
        final boolean a = record.type() == RecordTypes.A && record.rdataLength() == IPV4_LENGTH;
        final boolean aaaa = record.type() == RecordTypes.AAAA && record.rdataLength() == IPV6_LENGTH;
        if (!a && !aaaa) {
            return null;
        }

        final byte[] address = new byte[record.rdataLength()];
        System.arraycopy(bytes, record.rdataOffset(), address, 0, address.length);
        try {
            return InetAddress.getByAddress(address);
        } catch (final UnknownHostException e) {
            return null;
        }
    }

    /**
     * {@code record} briefly: an address for A and AAAA, the type and the target for CNAME and
     * PTR, else the type's name.
     */
    /* package */ static String summary(
            final byte[] bytes,
            final Message.Record record) {
        final InetAddress address = address(bytes, record);
        if (address != null) {
            return InetAddresses.toAddrString(address);
        }

        if (record.type() == RecordTypes.CNAME || record.type() == RecordTypes.PTR) {
            final StringBuilder target = new StringBuilder();
            try {
                readName(bytes, record.rdataOffset(), target);
                return RecordTypes.name(record.type()) + " " + target;
            } catch (final DnsWireException e) {
                return RecordTypes.name(record.type());
            }
        }

        return RecordTypes.name(record.type());
    }

}
