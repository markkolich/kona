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

package kona.engine.net;

import com.google.common.net.InetAddresses;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * An IPv4 or IPv6 network, e.g. {@code 192.168.0.0/16} or {@code fc00::/7}. A network of one family
 * never contains an address of the other, except that IPv4-mapped IPv6 addresses
 * ({@code ::ffff:192.168.77.53}) are treated as the IPv4 address they carry.
 */
public final class Cidr {

    private static final int BITS_PER_BYTE = 8;
    private static final int BYTE_MASK = 0xFF;
    private static final int IPV4_LENGTH = 4;
    private static final int IPV6_LENGTH = 16;
    private static final int MAPPED_PREFIX_ZEROS = 10;

    private final byte[] network_;
    private final int prefixLength_;

    private Cidr(
            final byte[] network,
            final int prefixLength) {
        network_ = network;
        prefixLength_ = prefixLength;
    }

    /**
     * Parses {@code address/prefix}, or a bare address as a single host (/32 or /128). Never
     * looks anything up in DNS.
     *
     * @throws IllegalArgumentException if it isn't a network
     */
    public static Cidr parse(
            final String value) {
        final String trimmed = value.trim();
        final int slash = trimmed.indexOf('/');
        final String host = slash < 0 ? trimmed : trimmed.substring(0, slash);
        if (!InetAddresses.isInetAddress(host)) {
            throw new IllegalArgumentException("Not an IP address: " + value);
        }

        final byte[] address = InetAddresses.forString(host).getAddress();
        final int maxPrefix = address.length * BITS_PER_BYTE;
        final int prefixLength;
        try {
            prefixLength = slash < 0 ? maxPrefix : Integer.parseInt(trimmed.substring(slash + 1));
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("Not a prefix length: " + value, e);
        }

        if (prefixLength < 0 || prefixLength > maxPrefix) {
            throw new IllegalArgumentException("Prefix length out of range: " + value);
        }

        return new Cidr(mask(address, prefixLength), prefixLength);
    }

    /**
     * The network of the first {@code prefixLength} bits of {@code address}, an IPv4 address's 4
     * bytes or an IPv6 address's 16.
     *
     * @throws IllegalArgumentException if it isn't a network
     */
    public static Cidr of(
            final byte[] address,
            final int prefixLength) {
        if (address.length != IPV4_LENGTH && address.length != IPV6_LENGTH) {
            throw new IllegalArgumentException("Not an IP address: " + address.length + " bytes");
        }

        if (prefixLength < 0 || prefixLength > address.length * BITS_PER_BYTE) {
            throw new IllegalArgumentException("Prefix length out of range: " + prefixLength);
        }

        return new Cidr(mask(address, prefixLength), prefixLength);
    }

    public boolean contains(
            final InetAddress address) {
        final byte[] bytes = unmapped(address.getAddress());
        if (bytes.length != network_.length) {
            return false;
        }

        return Arrays.equals(mask(bytes, prefixLength_), network_);
    }

    /**
     * Whether all of {@code network} is within this one.
     */
    public boolean contains(
            final Cidr network) {
        return network.network_.length == network_.length && network.prefixLength_ >= prefixLength_
                && Arrays.equals(mask(network.network_, prefixLength_), network_);
    }

    public int prefixLength() {
        return prefixLength_;
    }

    @Override
    public boolean equals(
            final Object other) {
        return other instanceof Cidr that && prefixLength_ == that.prefixLength_
                && Arrays.equals(network_, that.network_);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(network_) + prefixLength_;
    }

    @Override
    public String toString() {
        try {
            return InetAddresses.toAddrString(InetAddress.getByAddress(network_)) + "/" + prefixLength_;
        } catch (final UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The IPv4 address an IPv4-mapped IPv6 address ({@code ::ffff:a.b.c.d}) carries, else the
     * address as it is.
     */
    private static byte[] unmapped(
            final byte[] address) {
        if (address.length != IPV6_LENGTH) {
            return address;
        }

        for (int i = 0; i < MAPPED_PREFIX_ZEROS; i++) {
            if (address[i] != 0) {
                return address;
            }
        }

        if (address[MAPPED_PREFIX_ZEROS] != (byte) BYTE_MASK || address[MAPPED_PREFIX_ZEROS + 1] != (byte) BYTE_MASK) {
            return address;
        }

        final byte[] ipv4 = new byte[IPV4_LENGTH];
        System.arraycopy(address, IPV6_LENGTH - IPV4_LENGTH, ipv4, 0, IPV4_LENGTH);

        return ipv4;
    }

    private static byte[] mask(
            final byte[] address,
            final int prefixLength) {
        final byte[] masked = address.clone();
        for (int i = 0; i < masked.length; i++) {
            final int bits = Math.max(0, Math.min(BITS_PER_BYTE, prefixLength - i * BITS_PER_BYTE));
            masked[i] = (byte) (masked[i] & (BYTE_MASK << (BITS_PER_BYTE - bits)));
        }

        return masked;
    }

}
