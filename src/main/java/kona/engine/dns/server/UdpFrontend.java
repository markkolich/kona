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

import io.netty.buffer.Unpooled;
import io.netty.channel.AddressedEnvelope;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramPacket;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.dns.DatagramDnsQuery;
import io.netty.handler.codec.dns.DatagramDnsQueryDecoder;
import io.netty.handler.codec.dns.DatagramDnsResponse;
import io.netty.handler.codec.dns.DatagramDnsResponseEncoder;
import io.netty.handler.codec.dns.DnsOpCode;
import io.netty.handler.codec.dns.DnsResponse;
import io.netty.handler.codec.dns.DnsResponseCode;
import io.netty.handler.flush.FlushConsolidationHandler;
import kona.engine.dns.resolve.Answer;
import kona.engine.dns.resolve.Request;
import kona.engine.dns.resolve.Resolver;

import java.net.InetSocketAddress;

/**
 * The UDP listener: Netty's codec decodes each datagram into a query, the resolver answers it, and
 * the answer goes back to its sender. Datagrams that aren't a query (garbage, or a response, which
 * would make Kona a reflector) are counted and dropped, and the listener carries on.
 */
@ChannelHandler.Sharable
public final class UdpFrontend extends SimpleChannelInboundHandler<DatagramDnsQuery> {

    private static final int MAX_FLUSH_BATCH = 64;

    private final Resolver resolver_;

    public UdpFrontend(
            final Resolver resolver) {
        resolver_ = resolver;
    }

    /**
     * The listener's pipeline: hold flushes, decode, encode Kona's own answers, and this.
     *
     * <p>Answers written while a burst of queries is being read (one {@code recvmmsg} under epoll)
     * are flushed together when the read completes, and answers written outside a read (relayed
     * from upstream) at the end of the loop's current task: under epoll, each such batch leaves in
     * one {@code sendmmsg}.
     */
    public void addTo(
            final ChannelPipeline pipeline) {
        pipeline.addLast(new FlushConsolidationHandler(MAX_FLUSH_BATCH, true), new DatagramDnsQueryDecoder(),
                new ResponseEncoder(), this);
    }

    @Override
    protected void channelRead0(
            final ChannelHandlerContext ctx,
            final DatagramDnsQuery query) {
        final InetSocketAddress client = query.sender();
        final InetSocketAddress local = query.recipient();
        final int id = query.id();
        final DnsOpCode opCode = query.opCode();
        final Request request = Messages.request(query, client, Request.Transport.UDP);
        resolver_.resolve(request, new Resolver.Reply() {
            @Override
            public void answer(
                    final Answer answer) {
                ctx.writeAndFlush(Messages.response(new DatagramDnsResponse(local, client, id, opCode,
                        DnsResponseCode.valueOf(answer.rcode())), request, answer));
            }

            @Override
            public void relay(
                    final byte[] message) {
                ctx.writeAndFlush(new DatagramPacket(Unpooled.wrappedBuffer(message), client));
            }
        });
    }

    @Override
    public void exceptionCaught(
            final ChannelHandlerContext ctx,
            final Throwable cause) {
        // Never close the listener, over anything.
        if (cause instanceof DecoderException) {
            // A datagram the decoder couldn't read as a query.
            resolver_.malformed();
        } else {
            // Thrown while answering one it could: a bug, which counted as malformed went unseen.
            resolver_.failed(Request.Transport.UDP, cause);
        }
    }

    /**
     * Netty's encoder for Kona's own answers, which lets everything else (upstream answers, already
     * encoded) pass: its message type, an {@link AddressedEnvelope}, matches those too.
     */
    private static final class ResponseEncoder extends DatagramDnsResponseEncoder {

        @Override
        public boolean acceptOutboundMessage(
                final Object msg) throws Exception {
            return msg instanceof AddressedEnvelope<?, ?> envelope && envelope.content() instanceof DnsResponse;
        }

    }

}
