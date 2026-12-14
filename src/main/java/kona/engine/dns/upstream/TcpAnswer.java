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

package kona.engine.dns.upstream;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;

import java.net.InetSocketAddress;

/**
 * The answer to an {@link Exchange}'s question asked again over TCP of {@code server}, for a
 * truncated answer over UDP: passed to the exchange, as is the connection closing or failing
 * first.
 */
/* package */ final class TcpAnswer extends SimpleChannelInboundHandler<ByteBuf> {

    private final Exchange exchange_;
    private final InetSocketAddress server_;

    /* package */ TcpAnswer(
            final Exchange exchange,
            final InetSocketAddress server) {
        exchange_ = exchange;
        server_ = server;
    }

    @Override
    public void channelInactive(
            final ChannelHandlerContext ctx) {
        exchange_.fail("TCP connection to " + server_.getAddress().getHostAddress() + " closed without an answer");
    }

    @Override
    public void exceptionCaught(
            final ChannelHandlerContext ctx,
            final Throwable cause) {
        exchange_.fail("TCP to " + server_.getAddress().getHostAddress() + " failed: " + cause.getMessage());
    }

    @Override
    protected void channelRead0(
            final ChannelHandlerContext ctx,
            final ByteBuf frame) {
        exchange_.answeredOverTcp(server_, frame);
    }

}
