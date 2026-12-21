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

package kona.engine.dns.resolve;

import com.google.common.collect.ImmutableList;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * An answer Kona makes itself, from the hosts file or its rules, for the front end to encode.
 *
 * <p>{@code rcode}: its response code. {@code authoritative}: the AA bit: set for answers from the
 * hosts file, as dnsmasq sets it. {@code records}: its records, all for the question's name.
 */
public record Answer(
        int rcode,
        boolean authoritative,
        List<Record> records) {

    public Answer {
        checkNotNull(records, "Records cannot be null.");
    }

    /**
     * An A, AAAA or PTR record.
     *
     * <p>{@code type}: its record type. {@code ttl}: its TTL in seconds. {@code address}: an A or
     * AAAA record's address, else null. {@code target}: a PTR record's name, else null.
     */
    public record Record(
            int type,
            long ttl,
            @Nullable InetAddress address,
            @Nullable String target) {

    }

    public static Answer of(
            final int rcode) {
        return new Answer(rcode, false, ImmutableList.of());
    }

}
