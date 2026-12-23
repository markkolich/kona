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

import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.RecordTypes;
import kona.engine.dns.cache.ResponseCache;

/**
 * What {@link UpstreamResolver} makes of upstream's answers and asks upstream with: the cache key
 * a client's query is answered from, the EDNS a question is asked with, an answer as one client
 * gets it, and whether an answer is one, or an error or cut short.
 */
/* package */ final class UpstreamMessages {

    // An OPT record's TTL: its top byte is the extended RCODE (RFC 6891 6.1.3).
    private static final int EXTENDED_RCODE_SHIFT = 24;

    private UpstreamMessages() {
    }

    /* package */ static ResponseCache.Key key(
            final String name,
            final Request request) {
        return new ResponseCache.Key(name, request.type(), request.dnsClass(),
                request.edns() != null && request.edns().dnssecOk(), request.checkingDisabled());
    }

    /**
     * The EDNS a question is asked of upstream with: always some, whatever the client sent, so an
     * answer up to {@link Message#MAX_UDP_PAYLOAD} comes in one datagram and is cached once for
     * clients with EDNS and without; the DO bit as {@code key} has it.
     */
    /* package */ static Request.Edns upstreamEdns(
            final ResponseCache.Key key) {
        return new Request.Edns(Message.MAX_UDP_PAYLOAD, key.dnssecOk(), null);
    }

    /**
     * Whether {@code response} answers its question, NOERROR or NXDOMAIN (with no extended RCODE in
     * an OPT record) and whole, rather than being an error (SERVFAIL, REFUSED, FORMERR, NOTIMP,
     * BADVERS, ...) or truncated (over TLS, which isn't asked again over TCP): either says
     * something of the server or the transport, and nothing of the name.
     */
    /* package */ static boolean isAnswer(
            final Message response) {
        final int rcode = response.rcode();
        if ((rcode != Rcodes.NOERROR && rcode != Rcodes.NXDOMAIN) || response.isTruncated()) {
            return false;
        }

        for (final Message.Record record : response.records()) {
            if (record.type() == RecordTypes.OPT && record.ttl() >>> EXTENDED_RCODE_SHIFT != 0) {
                return false;
            }
        }

        return true;
    }

    /**
     * An upstream (or cached) answer for one client: its ID, its spelling of the name, Kona's own
     * OPT record if the client sent one (with its DO bit) and none if it didn't, and short enough
     * for it. Upstream's own OPT record goes, with its options (padding, a cookie, an extended
     * error). An answer whose OPT record can't be taken out ({@link Message#withoutOpt}: not the
     * last record, or an extended RCODE, which a question asked at EDNS version 0 without a cookie
     * never gets; and never cached) is relayed with it as it came, even to a client that sent none,
     * which RFC 6891 says not to do.
     */
    /* package */ static byte[] forClient(
            final Message response,
            final Request request) {
        final Message bare = response.withoutOpt();
        Message forClient = bare != null ? bare : response;
        if (bare != null && request.edns() != null) {
            final boolean dnssecOk = request.edns().dnssecOk();
            forClient = bare.withOpt(Message.MAX_UDP_PAYLOAD, dnssecOk);
        }

        return forClient.withId(request.id())
                .withQuestionName(request.name())
                .truncatedTo(request.maxResponseLength())
                .toBytes();
    }

}
