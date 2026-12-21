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

package kona.engine.dns.server;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.dns.DefaultDnsResponse;
import io.netty.handler.codec.dns.DnsOpCode;
import io.netty.handler.codec.dns.DnsQuery;
import io.netty.handler.codec.dns.DnsRecordDecoder;
import io.netty.handler.codec.dns.DnsResponseCode;
import io.netty.handler.codec.dns.TcpDnsQueryDecoder;
import io.netty.handler.codec.dns.TcpDnsResponseEncoder;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import kona.engine.dns.resolve.Answer;
import kona.engine.dns.resolve.Request;
import kona.engine.dns.resolve.Resolver;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/**
 * The TCP listener's connections (RFC 7766): each a stream of length-prefixed queries, answered in
 * whatever order the answers come. Connections from networks that aren't allowed are closed at
 * once; past {@code maxConnections}, so are new ones; and a connection that sends nothing for
 * {@code idleMillis} is closed. A connection that sends something that isn't a query is closed,
 * and one whose answers go unread is read no further until they are.
 *
 * <p>Confined to the event loop.
 */
public final class TcpFrontend extends ChannelInitializer<SocketChannel> {

    private static final int MAX_MESSAGE = 0xFFFF;
    private static final int LENGTH_FIELD = 2;

    private final Resolver resolver_;
    private final long idleMillis_;
    private final int maxConnections_;

    private int open_;
    private long refused_;

    public TcpFrontend(
            final Resolver resolver,
            final long idleMillis,
            final int maxConnections) {
        resolver_ = resolver;
        idleMillis_ = idleMillis;
        maxConnections_ = maxConnections;
    }

    /**
     * Connections open now.
     */
    public int getOpen() {
        return open_;
    }

    /**
     * Connections closed at once since startup: from a network that isn't allowed, or past the
     * limit.
     */
    public long getRefused() {
        return refused_;
    }

    @Override
    protected void initChannel(
            final SocketChannel channel) {
        channel.pipeline().addLast(
                new IdleStateHandler(0L, 0L, idleMillis_, TimeUnit.MILLISECONDS),
                new TcpDnsQueryDecoder(DnsRecordDecoder.DEFAULT, MAX_MESSAGE),
                new TcpDnsResponseEncoder(),
                new Connection());
    }

    private final class Connection extends SimpleChannelInboundHandler<DnsQuery> {

        private boolean counted_;

        @Override
        public void channelActive(
                final ChannelHandlerContext ctx) {
            final InetSocketAddress client = (InetSocketAddress) ctx.channel().remoteAddress();
            if (!resolver_.isAllowed(client.getAddress()) || open_ >= maxConnections_) {
                refused_++;
                ctx.close();
                return;
            }

            open_++;
            counted_ = true;
            ctx.fireChannelActive();
        }

        @Override
        public void channelInactive(
                final ChannelHandlerContext ctx) {
            if (counted_) {
                open_--;
                counted_ = false;
            }

            ctx.fireChannelInactive();
        }

        @Override
        protected void channelRead0(
                final ChannelHandlerContext ctx,
                final DnsQuery query) {
            final InetSocketAddress client = (InetSocketAddress) ctx.channel().remoteAddress();
            final Request request = Messages.request(query, client, Request.Transport.TCP);
            final int id = query.id();
            final DnsOpCode opCode = query.opCode();
            resolver_.resolve(request, new Resolver.Reply() {
                @Override
                public void answer(
                        final Answer answer) {
                    if (ctx.channel().isActive()) {
                        ctx.writeAndFlush(Messages.response(new DefaultDnsResponse(id, opCode,
                                DnsResponseCode.valueOf(answer.rcode())), request, answer));
                    }
                }

                @Override
                public void relay(
                        final byte[] message) {
                    if (ctx.channel().isActive()) {
                        final ByteBuf framed = ctx.alloc().buffer(LENGTH_FIELD + message.length);
                        framed.writeShort(message.length).writeBytes(message);
                        ctx.writeAndFlush(framed);
                    }
                }
            });
        }

        /**
         * Backpressure: a client that sends queries without reading their answers would otherwise
         * have them pile up in memory without limit. Past the write buffer's high water mark (64
         * KB), its queries are left unread until it reads; if it never does, nothing moves either
         * way and the idle timeout closes it.
         */
        @Override
        public void channelWritabilityChanged(
                final ChannelHandlerContext ctx) {
            final Channel channel = ctx.channel();
            channel.config().setAutoRead(channel.isWritable());
            ctx.fireChannelWritabilityChanged();
        }

        @Override
        public void userEventTriggered(
                final ChannelHandlerContext ctx,
                final Object event) {
            if (event instanceof IdleStateEvent) {
                ctx.close();
                return;
            }

            ctx.fireUserEventTriggered(event);
        }

        @Override
        public void exceptionCaught(
                final ChannelHandlerContext ctx,
                final Throwable cause) {
            if (cause instanceof DecoderException) {
                resolver_.malformed();
            } else if (!(cause instanceof IOException)) {
                // Not the connection failing (a reset, say), which is the client's business, but
                // a bug while answering a query.
                resolver_.failed(Request.Transport.TCP, cause);
            }

            ctx.close();
        }

    }

}
