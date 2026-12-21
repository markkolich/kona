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

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * A query as a client sent it, copied out of the decoded message, which is released before any
 * answer comes back from upstream.
 *
 * <p>{@code client}: who sent it. {@code transport}: how. {@code id}: its ID, which the answer
 * echoes. {@code opcode}: its opcode: 0 for a standard query, the only kind answered.
 * {@code questions}: how many questions it had: exactly one is answered. {@code name}: the (first)
 * question's name as asked, case kept, without the trailing dot; null for none. {@code type}: the
 * question's record type. {@code dnsClass}: the question's class. {@code recursionDesired}: the RD
 * bit. {@code z}: the header's AD and CD bits, as Netty's {@code DnsMessage.z()} holds them.
 * {@code edns}: its EDNS OPT record, or null for none. {@code startNanos}: when it arrived, on
 * {@link System#nanoTime()}'s clock.
 */
public record Request(
        InetSocketAddress client,
        Transport transport,
        int id,
        int opcode,
        int questions,
        @Nullable String name,
        int type,
        int dnsClass,
        boolean recursionDesired,
        int z,
        @Nullable Edns edns,
        long startNanos) {

    private static final int CD_BIT = 0x1;
    private static final int MAX_TCP_MESSAGE = 0xFFFF;

    public Request {
        checkNotNull(client, "Client cannot be null.");
        checkNotNull(transport, "Transport cannot be null.");
    }

    public enum Transport {
        UDP,
        TCP
    }

    /**
     * An EDNS OPT record (RFC 6891).
     *
     * <p>{@code udpPayloadSize}: the largest UDP answer the client accepts. {@code dnssecOk}: the
     * DO bit: the client wants DNSSEC records. {@code clientSubnet}: the whole address in its
     * Client Subnet option (RFC 7871), which a forwarder adds to say whose query it is, or null;
     * believed only from a forwarder in {@code kona.dns.client-subnet-from}.
     */
    public record Edns(
            int udpPayloadSize,
            boolean dnssecOk,
            @Nullable InetAddress clientSubnet) {

    }

    /**
     * The CD bit: the client wants answers even if they failed DNSSEC validation.
     */
    public boolean checkingDisabled() {
        return (z & CD_BIT) != 0;
    }

    /**
     * The largest answer the client gets: over UDP, its EDNS payload size up to
     * {@link Message#MAX_UDP_PAYLOAD}, or 512 bytes without EDNS; over TCP, a whole DNS message.
     */
    public int maxResponseLength() {
        if (transport == Transport.TCP) {
            return MAX_TCP_MESSAGE;
        }

        return edns == null ? Message.MAX_UDP_WITHOUT_EDNS
                : Math.max(Message.MAX_UDP_WITHOUT_EDNS, Math.min(Message.MAX_UDP_PAYLOAD, edns.udpPayloadSize()));
    }

}
