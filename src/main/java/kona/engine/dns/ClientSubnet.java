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

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * EDNS Client Subnet (RFC 7871): the option a forwarder adds to a query to say whose query it is.
 * Kona reads it only to tell apart the clients behind a forwarder it trusts, such as a VPN server
 * that sends every device's DNS from its own address and adds each device's VPN address here. Only
 * a whole address counts (a /32 or a /128): a shorter prefix names a network, not a device.
 *
 * <p>Kona never passes the option on: its queries upstream carry an OPT record of its own.
 */
public final class ClientSubnet {

    /**
     * The option's code in an OPT record's data.
     */
    public static final int OPTION_CODE = 8;

    private static final int OPTION_HEADER_LENGTH = 4;
    private static final int FIXED_LENGTH = 4;
    private static final int FAMILY_IPV4 = 1;
    private static final int FAMILY_IPV6 = 2;
    private static final int IPV4_LENGTH = 4;
    private static final int IPV6_LENGTH = 16;
    private static final int BITS_PER_BYTE = 8;
    private static final int BYTE = 0xFF;

    private ClientSubnet() {
    }

    /**
     * The address in an OPT record's data ({@code rdata}, its options one after another), if it has
     * exactly one Client Subnet option and that names a whole address; else null, as for anything
     * malformed.
     */
    @Nullable
    public static InetAddress address(
            final byte[] rdata) {
        InetAddress found = null;
        int offset = 0;
        while (offset < rdata.length) {
            if (offset + OPTION_HEADER_LENGTH > rdata.length) {
                return null;
            }

            final int code = unsignedShort(rdata, offset);
            final int length = unsignedShort(rdata, offset + 2);
            final int data = offset + OPTION_HEADER_LENGTH;
            if (data + length > rdata.length) {
                return null;
            }

            if (code == OPTION_CODE) {
                if (found != null) {
                    // More than one (RFC 7871 7.1.1: FORMERR): believe neither.
                    return null;
                }

                found = wholeAddress(rdata, data, length);
                if (found == null) {
                    return null;
                }
            }

            offset = data + length;
        }

        return found;
    }

    @Nullable
    private static InetAddress wholeAddress(
            final byte[] rdata,
            final int offset,
            final int length) {
        if (length < FIXED_LENGTH) {
            return null;
        }

        final int family = unsignedShort(rdata, offset);
        final int sourcePrefix = rdata[offset + 2] & BYTE;
        final int scopePrefix = rdata[offset + 3] & BYTE;
        final int addressLength = length - FIXED_LENGTH;
        final int expected = addressLength(family);
        if (expected < 0 || addressLength != expected || sourcePrefix != expected * BITS_PER_BYTE
                || scopePrefix != 0) {
            return null;
        }

        final byte[] address = new byte[addressLength];
        System.arraycopy(rdata, offset + FIXED_LENGTH, address, 0, addressLength);
        try {
            return InetAddress.getByAddress(address);
        } catch (final UnknownHostException e) {
            return null;
        }
    }

    /**
     * How long an address of {@code family} is, in bytes: -1 for a family other than IPv4 and IPv6.
     */
    private static int addressLength(
            final int family) {
        if (family == FAMILY_IPV4) {
            return IPV4_LENGTH;
        } else if (family == FAMILY_IPV6) {
            return IPV6_LENGTH;
        }

        return -1;
    }

    private static int unsignedShort(
            final byte[] bytes,
            final int offset) {
        return (bytes[offset] & BYTE) << BITS_PER_BYTE | (bytes[offset + 1] & BYTE);
    }

}
