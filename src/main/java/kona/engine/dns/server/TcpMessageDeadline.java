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
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Closes a TCP connection whose query, once begun, hasn't all arrived {@code millis} after its
 * first byte. The idle timeout alone starts over with every byte, so a client sending one now and
 * then could hold a connection open with a query it never finishes, and enough such clients every
 * connection there is. Each message is a two-byte length and then that many bytes (RFC 1035
 * 4.2.2): this follows them as they arrive, and passes the bytes on as they came.
 *
 * <p>One per connection, confined to its event loop.
 */
/* package */ final class TcpMessageDeadline extends ChannelInboundHandlerAdapter {

    private static final int LENGTH_BYTES = 2;
    private static final int BYTE = 0xFF;

    private final long millis_;

    // The length's bytes read so far of the message under way, and the length they make.
    private int lengthRead_;
    private int length_;
    // The message's bytes still to come, once its length is read.
    private int remaining_;
    private ScheduledFuture<?> deadline_;

    /* package */ TcpMessageDeadline(
            final long millis) {
        millis_ = millis;
    }

    @Override
    public void channelRead(
            final ChannelHandlerContext ctx,
            final Object msg) {
        if (msg instanceof ByteBuf bytes) {
            follow(ctx, bytes);
        }

        ctx.fireChannelRead(msg);
    }

    @Override
    public void channelInactive(
            final ChannelHandlerContext ctx) {
        cancel();
        ctx.fireChannelInactive();
    }

    @Override
    public void handlerRemoved(
            final ChannelHandlerContext ctx) {
        cancel();
    }

    /**
     * Follows {@code bytes} through the messages they're part of, without reading them: a message's
     * first byte starts its deadline, and its last one ends it.
     */
    private void follow(
            final ChannelHandlerContext ctx,
            final ByteBuf bytes) {
        int at = bytes.readerIndex();
        final int end = bytes.writerIndex();
        while (at < end) {
            if (remaining_ > 0) {
                final int taken = Math.min(remaining_, end - at);
                remaining_ -= taken;
                at += taken;
                if (remaining_ == 0) {
                    cancel();
                }

                continue;
            }

            if (lengthRead_ == 0) {
                start(ctx);
            }

            length_ = length_ << Byte.SIZE | bytes.getByte(at) & BYTE;
            lengthRead_++;
            at++;
            if (lengthRead_ == LENGTH_BYTES) {
                remaining_ = length_;
                lengthRead_ = 0;
                length_ = 0;
                if (remaining_ == 0) {
                    cancel();
                }
            }
        }
    }

    private void start(
            final ChannelHandlerContext ctx) {
        cancel();
        deadline_ = ctx.executor().schedule(() -> expired(ctx), millis_, TimeUnit.MILLISECONDS);
    }

    /**
     * The message under way didn't all arrive in time: the connection goes.
     */
    private static void expired(
            final ChannelHandlerContext ctx) {
        ctx.close();
    }

    private void cancel() {
        if (deadline_ != null) {
            deadline_.cancel(false);
            deadline_ = null;
        }
    }

}
