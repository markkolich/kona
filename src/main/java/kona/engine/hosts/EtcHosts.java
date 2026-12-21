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

package kona.engine.hosts;

import com.google.common.base.CharMatcher;
import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.net.InetAddresses;
import kona.engine.net.Cidr;

import javax.annotation.Nullable;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * A hosts file (hosts(5)), as dnsmasq reads {@code /etc/hosts}: each line an address and the
 * names that resolve to it. A name may be on several lines, for several addresses (IPv4 and IPv6,
 * say); an address's first name in the file is what a reverse lookup of it answers. A name whose
 * addresses are all unspecified (0.0.0.0 or ::) is blocked: blocklists such as StevenBlack's are
 * hosts files of those.
 *
 * <p>Lines that aren't an address and a name are skipped and counted, as are names that aren't
 * host names, so a stray line never stops the rest loading. Immutable: a changed file is read
 * into a new one.
 */
public final class EtcHosts {

    private static final CharMatcher NAME_CHARS = CharMatcher.inRange('a', 'z')
            .or(CharMatcher.inRange('0', '9'))
            .or(CharMatcher.anyOf("-_."))
            .precomputed();
    private static final Splitter LINES = Splitter.on('\n');
    private static final Splitter FIELDS = Splitter.on(CharMatcher.whitespace()).omitEmptyStrings();
    private static final int MAX_NAME_LENGTH = 253;
    private static final int MAX_LABEL_LENGTH = 63;

    private final Map<String, Entry> names_;
    private final Map<InetAddress, String> reverse_;
    private final Stats stats_;

    /**
     * A name's addresses, in the file's order.
     */
    public record Entry(
            List<InetAddress> addresses) {

        public Entry {
            checkNotNull(addresses, "Addresses cannot be null.");
        }

        /**
         * Whether every address is 0.0.0.0 or ::, as blocklists point names they block.
         */
        public boolean isBlocked() {
            return addresses.stream().allMatch(InetAddress::isAnyLocalAddress);
        }

        public List<InetAddress> ipv4() {
            return addresses.stream().filter(Inet4Address.class::isInstance)
                    .collect(ImmutableList.toImmutableList());
        }

        public List<InetAddress> ipv6() {
            return addresses.stream().filter(Inet6Address.class::isInstance)
                    .collect(ImmutableList.toImmutableList());
        }

    }

    /**
     * What was read.
     *
     * <p>{@code source}: where from, e.g. "/etc/hosts". {@code lines}: lines in the file.
     * {@code names}: distinct names. {@code blockedNames}: names that only point at 0.0.0.0 or ::.
     * {@code skippedLines}: lines with an address that isn't one, or no names.
     * {@code skippedNames}: names that aren't host names.
     */
    public record Stats(
            String source,
            int lines,
            int names,
            int blockedNames,
            int skippedLines,
            int skippedNames) {

        public Stats {
            checkNotNull(source, "Source cannot be null.");
        }

    }

    private EtcHosts(
            final Map<String, Entry> names,
            final Map<InetAddress, String> reverse,
            final Stats stats) {
        names_ = names;
        reverse_ = reverse;
        stats_ = stats;
    }

    public static EtcHosts empty(
            final String source) {
        return new EtcHosts(ImmutableMap.of(), ImmutableMap.of(), new Stats(source, 0, 0, 0, 0, 0));
    }

    public static EtcHosts load(
            final Path path) throws IOException {
        // Decoded leniently: a stray byte that isn't UTF-8 only spoils its own line.
        return parse(path.toString(), new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    public static EtcHosts parse(
            final String source,
            final String content) {
        final Map<String, List<InetAddress>> names = Maps.newLinkedHashMap();
        final Map<InetAddress, String> reverse = Maps.newHashMap();
        int lines = 0;
        int skippedLines = 0;
        int skippedNames = 0;
        for (final String raw : LINES.split(content)) {
            lines++;
            final int hash = raw.indexOf('#');
            final String line = hash < 0 ? raw : raw.substring(0, hash);
            final List<String> fields = FIELDS.splitToList(line);
            if (fields.isEmpty()) {
                continue;
            }

            final InetAddress address = address(fields.get(0));
            if (address == null || fields.size() < 2) {
                skippedLines++;
                continue;
            }

            for (final String field : fields.subList(1, fields.size())) {
                final String name = name(field);
                if (name == null) {
                    skippedNames++;
                    continue;
                }

                final List<InetAddress> addresses = names.computeIfAbsent(name, n -> Lists.newArrayListWithCapacity(1));
                if (!addresses.contains(address)) {
                    addresses.add(address);
                }

                reverse.putIfAbsent(address, name);
            }
        }

        if (content.endsWith("\n")) {
            // The newline ends the last line rather than starting another.
            lines--;
        }

        // Most names in a blocklist have the one address 0.0.0.0: they share one entry.
        final Map<InetAddress, Entry> single = Maps.newHashMap();
        final ImmutableMap.Builder<String, Entry> entries = ImmutableMap.builderWithExpectedSize(names.size());
        int blocked = 0;
        for (final Map.Entry<String, List<InetAddress>> name : names.entrySet()) {
            final List<InetAddress> addresses = name.getValue();
            final Entry entry = addresses.size() == 1
                    ? single.computeIfAbsent(addresses.get(0), a -> new Entry(ImmutableList.of(a)))
                    : new Entry(ImmutableList.copyOf(addresses));
            if (entry.isBlocked()) {
                blocked++;
            }

            entries.put(name.getKey(), entry);
        }

        return new EtcHosts(entries.build(), ImmutableMap.copyOf(reverse),
                new Stats(source, lines, names.size(), blocked, skippedLines, skippedNames));
    }

    /**
     * The addresses of {@code name}, lower case and without the trailing dot.
     */
    public Optional<Entry> lookup(
            final String name) {
        return Optional.ofNullable(names_.get(name));
    }

    /**
     * The first name in the file for {@code address}.
     */
    public Optional<String> nameOf(
            final InetAddress address) {
        return Optional.ofNullable(reverse_.get(address));
    }

    /**
     * Whether the file has a name for any address in {@code network}.
     */
    public boolean hasAddressIn(
            final Cidr network) {
        return reverse_.keySet().stream().anyMatch(network::contains);
    }

    public Stats stats() {
        return stats_;
    }

    /**
     * An IPv4 or IPv6 literal; null for anything else, including IPv6 with a zone ("fe80::1%lo0"),
     * which means nothing to another host.
     */
    @Nullable
    private static InetAddress address(
            final String field) {
        if (field.indexOf('%') >= 0 || !InetAddresses.isInetAddress(field)) {
            return null;
        }

        return InetAddresses.forString(field);
    }

    /**
     * A host name, lower case and without the trailing dot: letters, digits, hyphens and
     * underscores (blocklists have those) in labels of 1 to 63; null for anything else.
     */
    @Nullable
    private static String name(
            final String field) {
        String name = field.toLowerCase(Locale.ROOT);
        if (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }

        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH || !NAME_CHARS.matchesAllOf(name)) {
            return null;
        }

        int labelStart = 0;
        for (int i = 0; i <= name.length(); i++) {
            if (i == name.length() || name.charAt(i) == '.') {
                final int length = i - labelStart;
                if (length == 0 || length > MAX_LABEL_LENGTH) {
                    return null;
                }

                labelStart = i + 1;
            }
        }

        return name;
    }

}
