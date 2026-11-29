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
 * Response codes by number (RFC 1035 4.1.1, RFC 6895), and their names for the query log.
 */
public final class Rcodes {

    public static final int NOERROR = 0;
    public static final int FORMERR = 1;
    public static final int SERVFAIL = 2;
    public static final int NXDOMAIN = 3;
    public static final int NOTIMP = 4;
    public static final int REFUSED = 5;

    private static final Map<Integer, String> NAMES = ImmutableMap.<Integer, String>builder()
            .put(NOERROR, "NOERROR")
            .put(FORMERR, "FORMERR")
            .put(SERVFAIL, "SERVFAIL")
            .put(NXDOMAIN, "NXDOMAIN")
            .put(NOTIMP, "NOTIMP")
            .put(REFUSED, "REFUSED")
            .put(6, "YXDOMAIN")
            .put(7, "YXRRSET")
            .put(8, "NXRRSET")
            .put(9, "NOTAUTH")
            .put(10, "NOTZONE")
            .build();

    private Rcodes() {
    }

    public static String name(
            final int rcode) {
        final String name = NAMES.get(rcode);
        return name != null ? name : "RCODE" + rcode;
    }

}
