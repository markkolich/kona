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

package kona.engine.dns.server;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.dns.DefaultDnsPtrRecord;
import io.netty.handler.codec.dns.DefaultDnsQuestion;
import io.netty.handler.codec.dns.DefaultDnsRawRecord;
import io.netty.handler.codec.dns.DnsQuery;
import io.netty.handler.codec.dns.DnsQuestion;
import io.netty.handler.codec.dns.DnsRawRecord;
import io.netty.handler.codec.dns.DnsRecord;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsResponse;
import io.netty.handler.codec.dns.DnsSection;
import kona.engine.dns.ClientSubnet;
import kona.engine.dns.Message;
import kona.engine.dns.Names;
import kona.engine.dns.resolve.Answer;
import kona.engine.dns.resolve.Request;

import java.net.InetSocketAddress;

/**
 * Between Netty's DNS messages and the resolver's: a decoded query to a {@link Request}, and an
 * {@link Answer} into the response Netty encodes.
 */
/* package */ final class Messages {

    private static final long DO_BIT = 0x8000L;
    private static final String ROOT = ".";

    private Messages() {
    }

    /* package */ static Request request(
            final DnsQuery query,
            final InetSocketAddress client,
            final Request.Transport transport) {
        final int questions = query.count(DnsSection.QUESTION);
        final DnsQuestion question = questions > 0 ? query.recordAt(DnsSection.QUESTION, 0) : null;
        Request.Edns edns = null;
        for (int i = 0; i < query.count(DnsSection.ADDITIONAL); i++) {
            final DnsRecord record = query.recordAt(DnsSection.ADDITIONAL, i);
            if (record.type() == DnsRecordType.OPT) {
                // Netty keeps an OPT record's data (its options) as a raw record's content.
                edns = new Request.Edns(record.dnsClass(), (record.timeToLive() & DO_BIT) != 0,
                        record instanceof DnsRawRecord raw ? ClientSubnet.address(ByteBufUtil.getBytes(raw.content()))
                                : null);
            }
        }

        return new Request(client, transport, query.id(), query.opCode().byteValue() & 0xF, questions,
                question == null ? null : Names.asAsked(question.name()),
                question == null ? 0 : question.type().intValue(),
                question == null ? 0 : question.dnsClass(),
                query.isRecursionDesired(), query.z(), edns, System.nanoTime());
    }

    /**
     * Fills {@code response} with {@code answer} to {@code request}: the question as asked, the
     * records, and an OPT record if the query had one.
     */
    /* package */ static <R extends DnsResponse> R response(
            final R response,
            final Request request,
            final Answer answer) {
        response.setAuthoritativeAnswer(answer.authoritative());
        response.setRecursionDesired(request.recursionDesired());
        response.setRecursionAvailable(true);
        if (request.name() != null) {
            final String name = request.name() + ".";
            response.addRecord(DnsSection.QUESTION, new DefaultDnsQuestion(name, DnsRecordType.valueOf(request.type()),
                    request.dnsClass()));
            for (final Answer.Record record : answer.records()) {
                response.addRecord(DnsSection.ANSWER, record(name, request.dnsClass(), record));
            }
        }

        if (request.edns() != null) {
            // Advertising the most Kona accepts over UDP, as it sends.
            final DnsRecord opt = new DefaultDnsRawRecord(ROOT, DnsRecordType.OPT, Message.MAX_UDP_PAYLOAD, 0L,
                    Unpooled.EMPTY_BUFFER);
            response.addRecord(DnsSection.ADDITIONAL, opt);
        }

        return response;
    }

    private static DnsRecord record(
            final String name,
            final int dnsClass,
            final Answer.Record record) {
        if (record.address() == null) {
            return new DefaultDnsPtrRecord(name, dnsClass, record.ttl(), record.target() + ".");
        }

        final byte[] address = record.address().getAddress();
        return new DefaultDnsRawRecord(name, DnsRecordType.valueOf(record.type()), dnsClass, record.ttl(),
                Unpooled.wrappedBuffer(address));
    }

}
