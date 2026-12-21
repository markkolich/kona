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

import com.google.common.base.Splitter;
import com.google.common.net.InetAddresses;
import kona.engine.net.Cidr;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Domain names as Kona compares them: lower case, without the trailing dot, the root as the empty
 * string. DNS names are case insensitive (RFC 4343), but answers spell the name as the question
 * did.
 */
public final class Names {

    private static final String IPV4_REVERSE = ".in-addr.arpa";
    private static final String IPV6_REVERSE = ".ip6.arpa";
    private static final int IPV4_LABELS = 4;
    private static final int IPV6_NIBBLES = 32;
    private static final int MAX_OCTET = 255;
    private static final int MAX_NAME_LENGTH = 253;
    private static final int HEX = 16;
    private static final int NIBBLE_BITS = 4;
    private static final int IPV6_BYTES = 16;

    private static final char FIRST_PRINTABLE = 0x21;
    private static final char LAST_PRINTABLE = 0x7E;

    private static final Splitter DOTS = Splitter.on('.');

    /**
     * The network a name in the reverse tree is about.
     *
     * <p>{@code network}: the network its address labels spell out. {@code below}: whether the name
     * has other labels in front of those, so it's a name under the network's own rather than the
     * network's.
     */
    public record ReverseNetwork(
            Cidr network,
            boolean below) {

        public ReverseNetwork {
            checkNotNull(network, "Network cannot be null.");
        }

    }

    private Names() {
    }

    /**
     * {@code name} (as Netty decodes a question: "Example.COM.") lower cased and without the
     * trailing dot: "example.com". The root is "".
     */
    public static String normalize(
            final String name) {
        final String trimmed = name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
        return trimmed.toLowerCase(Locale.ROOT);
    }

    /**
     * {@code name} without the trailing dot, its case kept, for answers to spell it as asked.
     */
    public static String asAsked(
            final String name) {
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }

    /**
     * Whether a name Kona will answer or forward: printable ASCII (international names travel as
     * punycode), no empty labels, at most 253 characters.
     */
    public static boolean isValid(
            final String name) {
        if (name.length() > MAX_NAME_LENGTH || name.startsWith(".") || name.contains("..")) {
            return false;
        }

        for (int i = 0; i < name.length(); i++) {
            final char c = name.charAt(i);
            if (c < FIRST_PRINTABLE || c > LAST_PRINTABLE) {
                return false;
            }
        }

        return true;
    }

    /**
     * A plain name: one label, without dots, like "printer" (dnsmasq's domain-needed never sends
     * those upstream). The root isn't one.
     */
    public static boolean isPlain(
            final String name) {
        return !name.isEmpty() && name.indexOf('.') < 0;
    }

    /**
     * Whether {@code name} is {@code domain} or under it.
     */
    public static boolean isWithin(
            final String name,
            final String domain) {
        return name.equals(domain) || (name.endsWith(domain) && name.length() > domain.length()
                && name.charAt(name.length() - domain.length() - 1) == '.');
    }

    /**
     * The address a reverse lookup asks about: {@code 53.77.168.192.in-addr.arpa} is 192.168.77.53,
     * and an {@code ip6.arpa} name of 32 nibbles an IPv6 address. Empty for anything else, partial
     * names (whole networks) included.
     */
    public static Optional<InetAddress> reverseAddress(
            final String name) {
        if (name.endsWith(IPV4_REVERSE)) {
            return reverseIpv4(name.substring(0, name.length() - IPV4_REVERSE.length()));
        }

        if (name.endsWith(IPV6_REVERSE)) {
            return reverseIpv6(name.substring(0, name.length() - IPV6_REVERSE.length()));
        }

        return Optional.empty();
    }

    /**
     * The network a name in the reverse tree is about, read from the address labels nearest
     * {@code in-addr.arpa} or {@code ip6.arpa}: {@code 77.168.192.in-addr.arpa} is 192.168.77.0/24,
     * and {@code 53.77.168.192.in-addr.arpa} 192.168.77.53/32. Labels in front of those don't change
     * the network, so DNS-SD's {@code lb._dns-sd._udp.0.77.168.192.in-addr.arpa} is 192.168.77.0/32,
     * with {@link ReverseNetwork#below()} set. Empty for a name outside the reverse tree, or with
     * no address labels at all.
     */
    public static Optional<ReverseNetwork> reverseNetwork(
            final String name) {
        if (name.endsWith(IPV4_REVERSE)) {
            return readReverseNetwork(name.substring(0, name.length() - IPV4_REVERSE.length()), false);
        }

        if (name.endsWith(IPV6_REVERSE)) {
            return readReverseNetwork(name.substring(0, name.length() - IPV6_REVERSE.length()), true);
        }

        return Optional.empty();
    }

    /**
     * The name a reverse lookup of {@code address} asks for: {@code 53.77.168.192.in-addr.arpa}.
     */
    public static String reverseName(
            final InetAddress address) {
        final byte[] bytes = address.getAddress();
        final StringBuilder name = new StringBuilder();
        if (bytes.length == IPV4_LABELS) {
            for (int i = bytes.length - 1; i >= 0; i--) {
                name.append(bytes[i] & MAX_OCTET).append('.');
            }

            return name.append("in-addr.arpa").toString();
        }

        for (int i = bytes.length - 1; i >= 0; i--) {
            name.append(Character.forDigit(bytes[i] & 0xF, HEX)).append('.')
                    .append(Character.forDigit((bytes[i] >> NIBBLE_BITS) & 0xF, HEX))
                    .append('.');
        }

        return name.append("ip6.arpa").toString();
    }

    private static Optional<InetAddress> reverseIpv4(
            final String labels) {
        final List<String> octets = DOTS.splitToList(labels);
        if (octets.size() != IPV4_LABELS) {
            return Optional.empty();
        }

        final StringBuilder address = new StringBuilder();
        for (int i = octets.size() - 1; i >= 0; i--) {
            final int octet = octet(octets.get(i));
            if (octet < 0) {
                return Optional.empty();
            }

            address.append(octet);
            if (i > 0) {
                address.append('.');
            }
        }

        return Optional.of(InetAddresses.forString(address.toString()));
    }

    /**
     * The network the address labels at the end of {@code labels} name, most significant last:
     * up to 4 octets, or up to 32 nibbles when {@code ipv6}.
     */
    private static Optional<ReverseNetwork> readReverseNetwork(
            final String labels,
            final boolean ipv6) {
        final List<String> parts = DOTS.splitToList(labels);
        final int maxLabels = ipv6 ? IPV6_NIBBLES : IPV4_LABELS;
        final byte[] network = new byte[ipv6 ? IPV6_BYTES : IPV4_LABELS];
        int read = 0;
        while (read < maxLabels && read < parts.size()) {
            final String label = parts.get(parts.size() - 1 - read);
            final int value = ipv6 ? nibble(label) : octet(label);
            if (value < 0) {
                break;
            }

            if (ipv6) {
                network[read / 2] |= (byte) (read % 2 == 0 ? value << NIBBLE_BITS : value);
            } else {
                network[read] = (byte) value;
            }

            read++;
        }

        if (read == 0) {
            return Optional.empty();
        }

        final int prefixLength = read * (ipv6 ? NIBBLE_BITS : Byte.SIZE);
        return Optional.of(new ReverseNetwork(Cidr.of(network, prefixLength), read < parts.size()));
    }

    /**
     * A reverse-tree label's octet, 0 to 255, or -1 if it isn't one.
     */
    private static int octet(
            final String label) {
        if (label.isEmpty() || label.length() > 3 || !label.chars().allMatch(Character::isDigit)) {
            return -1;
        }

        final int value = Integer.parseInt(label);
        return value > MAX_OCTET ? -1 : value;
    }

    /**
     * An {@code ip6.arpa} label's nibble, 0 to 15, or -1 if it isn't one.
     */
    private static int nibble(
            final String label) {
        return label.length() == 1 ? Character.digit(label.charAt(0), HEX) : -1;
    }

    private static Optional<InetAddress> reverseIpv6(
            final String labels) {
        final List<String> nibbles = DOTS.splitToList(labels);
        if (nibbles.size() != IPV6_NIBBLES) {
            return Optional.empty();
        }

        final byte[] address = new byte[IPV6_BYTES];
        for (int i = 0; i < IPV6_NIBBLES; i++) {
            final int value = nibble(nibbles.get(IPV6_NIBBLES - 1 - i));
            if (value < 0) {
                return Optional.empty();
            }

            address[i / 2] |= (byte) (i % 2 == 0 ? value << NIBBLE_BITS : value);
        }

        try {
            return Optional.of(InetAddress.getByAddress(address));
        } catch (final UnknownHostException e) {
            return Optional.empty();
        }
    }

}
