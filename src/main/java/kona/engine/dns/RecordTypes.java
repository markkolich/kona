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

import com.google.common.collect.ImmutableMap;

import java.util.Map;

/**
 * Record types by number (RFC 1035 and later), and their names for the query log.
 */
public final class RecordTypes {

    public static final int A = 1;
    public static final int NS = 2;
    public static final int CNAME = 5;
    public static final int SOA = 6;
    public static final int PTR = 12;
    public static final int MX = 15;
    public static final int TXT = 16;
    public static final int AAAA = 28;
    public static final int SRV = 33;
    public static final int OPT = 41;
    public static final int SVCB = 64;
    public static final int HTTPS = 65;
    public static final int IXFR = 251;
    public static final int AXFR = 252;
    public static final int ANY = 255;

    private static final Map<Integer, String> NAMES = ImmutableMap.<Integer, String>builder()
            .put(A, "A")
            .put(NS, "NS")
            .put(CNAME, "CNAME")
            .put(SOA, "SOA")
            .put(PTR, "PTR")
            .put(MX, "MX")
            .put(TXT, "TXT")
            .put(AAAA, "AAAA")
            .put(SRV, "SRV")
            .put(35, "NAPTR")
            .put(39, "DNAME")
            .put(OPT, "OPT")
            .put(43, "DS")
            .put(46, "RRSIG")
            .put(47, "NSEC")
            .put(48, "DNSKEY")
            .put(50, "NSEC3")
            .put(SVCB, "SVCB")
            .put(HTTPS, "HTTPS")
            .put(99, "SPF")
            .put(IXFR, "IXFR")
            .put(AXFR, "AXFR")
            .put(ANY, "ANY")
            .put(257, "CAA")
            .build();

    private RecordTypes() {
    }

    /**
     * "A", "HTTPS", ..., or "TYPE1234" for one without a name here (RFC 3597's spelling).
     */
    public static String name(
            final int type) {
        final String name = NAMES.get(type);
        return name != null ? name : "TYPE" + type;
    }

    /**
     * The type named {@code name} ("aaaa" or "AAAA", or "TYPE28"), or -1.
     */
    public static int parse(
            final String name) {
        final String upper = name.trim().toUpperCase(java.util.Locale.ROOT);
        for (final Map.Entry<Integer, String> entry : NAMES.entrySet()) {
            if (entry.getValue().equals(upper)) {
                return entry.getKey();
            }
        }

        if (upper.startsWith("TYPE")) {
            try {
                final int type = Integer.parseInt(upper.substring("TYPE".length()));
                return type >= 0 && type <= 0xFFFF ? type : -1;
            } catch (final NumberFormatException e) {
                return -1;
            }
        }

        return -1;
    }

}
