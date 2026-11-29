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

import com.google.common.base.Splitter;
import com.google.common.net.InetAddresses;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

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
     * The address a reverse lookup asks about: {@code 10.1.168.192.in-addr.arpa} is 192.168.1.10,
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
     * The name a reverse lookup of {@code address} asks for: {@code 10.1.168.192.in-addr.arpa}.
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
                    .append(Character.forDigit((bytes[i] >> NIBBLE_BITS) & 0xF, HEX)).append('.');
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
            final String octet = octets.get(i);
            if (octet.isEmpty() || octet.length() > 3 || !octet.chars().allMatch(Character::isDigit)
                    || Integer.parseInt(octet) > MAX_OCTET) {
                return Optional.empty();
            }
            address.append(Integer.parseInt(octet));
            if (i > 0) {
                address.append('.');
            }
        }
        return Optional.of(InetAddresses.forString(address.toString()));
    }

    private static Optional<InetAddress> reverseIpv6(
            final String labels) {
        final List<String> nibbles = DOTS.splitToList(labels);
        if (nibbles.size() != IPV6_NIBBLES) {
            return Optional.empty();
        }
        final byte[] address = new byte[IPV6_BYTES];
        for (int i = 0; i < IPV6_NIBBLES; i++) {
            final String nibble = nibbles.get(IPV6_NIBBLES - 1 - i);
            final int value = nibble.length() == 1 ? Character.digit(nibble.charAt(0), HEX) : -1;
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
