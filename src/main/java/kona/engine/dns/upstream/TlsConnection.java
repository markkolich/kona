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

package kona.engine.dns.upstream;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.dns.DefaultDnsQuery;
import io.netty.handler.codec.dns.TcpDnsQueryEncoder;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.SslHandshakeCompletionEvent;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import kona.engine.dns.DnsWireException;
import kona.engine.dns.Message;
import kona.engine.dns.loop.NettyLoop;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * One upstream server's DNS over TLS connection (RFC 7858): opened when a question first needs it,
 * kept open and reused, its questions pipelined and their answers matched by ID and question
 * (RFC 7766 6.2.1.1). Closed after {@link #IDLE_SECONDS} with no question waiting.
 *
 * <p>At most one connection attempt at a time, and nothing is remembered of a failed one: the
 * next question tries again, so a server that comes back (or a clock set right by NTP, which a
 * certificate check needs) works again at once.
 *
 * <p>A question that gives up (its time ran out, or another server answered first) keeps its ID
 * until its answer arrives, which is then dropped quietly, or the connection closes: so a late
 * answer isn't taken for a stray one.
 *
 * <p>Confined to the event loop.
 */
/* package */ final class TlsConnection {

    private static final Logger LOG = LoggerFactory.getLogger(TlsConnection.class);

    /* package */ static final int IDLE_SECONDS = 30;
    /* package */ static final int MAX_LIVE = 512;
    /* package */ static final int MAX_ABANDONED = 4_096;

    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int HANDSHAKE_TIMEOUT_MILLIS = 10_000;
    private static final long WARN_EVERY_NANOS = TimeUnit.MINUTES.toNanos(1L);
    private static final int MAX_ID = 0x10000;
    private static final int MAX_TCP_FRAME = 0xFFFF + 2;
    private static final int LENGTH_FIELD = 2;

    private final NettyLoop loop_;
    private final InetSocketAddress server_;
    private final String tlsName_;
    private final SslContext sslContext_;
    private final Forwarder.ServerStats stats_;
    private final SecureRandom random_;

    private final List<Ticket> queued_;
    private final Map<Integer, Ticket> live_;
    private final Set<Integer> abandoned_;

    private Channel channel_;
    private boolean ready_;
    private boolean answered_;
    private long lastWarnNanos_;

    /**
     * What becomes of a question asked over the connection. Called on the event loop, at most
     * once, and never after the ticket is abandoned.
     */
    /* package */ interface Listener {

        void answered(
                final Message response);

        void failed(
                final String reason);

    }

    /**
     * One question on the connection.
     */
    /* package */ final class Ticket {

        private final Forwarder.Question question_;
        private final Listener listener_;
        private final long deadlineNanos_;
        private int id_;
        private boolean afterAnswer_;
        private boolean retried_;
        private boolean done_;

        private Ticket(
                final Forwarder.Question question,
                final Listener listener,
                final long deadlineNanos) {
            id_ = -1;

            question_ = question;
            listener_ = listener;
            deadlineNanos_ = deadlineNanos;
        }

        /**
         * Gives up on the question: nothing more is heard of it, and its ID stays taken until its
         * answer arrives or the connection closes.
         */
        /* package */ void abandon() {
            if (done_) {
                return;
            }

            done_ = true;
            queued_.remove(this);
            if (id_ >= 0 && live_.get(id_) == this) {
                live_.remove(id_);
                abandoned_.add(id_);
                if (abandoned_.size() > MAX_ABANDONED && channel_ != null) {
                    // An upstream that leaves this many questions unanswered is broken: start over.
                    channel_.close();
                }
            }
        }

        private void answered(
                final Message response) {
            if (!done_) {
                done_ = true;
                listener_.answered(response);
            }
        }

        private void failed(
                final String reason) {
            if (!done_) {
                done_ = true;
                listener_.failed(reason);
            }
        }

    }

    /* package */ TlsConnection(
            final NettyLoop loop,
            final InetSocketAddress server,
            final String tlsName,
            final SslContext sslContext,
            final Forwarder.ServerStats stats,
            final SecureRandom random) {
        queued_ = Lists.newArrayList();
        live_ = Maps.newHashMap();
        abandoned_ = Sets.newHashSet();
        lastWarnNanos_ = System.nanoTime() - WARN_EVERY_NANOS;

        loop_ = loop;
        server_ = server;
        tlsName_ = tlsName;
        sslContext_ = sslContext;
        stats_ = stats;
        random_ = random;
    }

    /**
     * Asks {@code question}, connecting first if need be. The listener may hear at once, before
     * this returns, if too many questions are waiting.
     *
     * <p>{@code deadlineNanos}: when the question gives up ({@link System#nanoTime()}): no retry
     * after it.
     */
    /* package */ Ticket ask(
            final Forwarder.Question question,
            final Listener listener,
            final long deadlineNanos) {
        final Ticket ticket = new Ticket(question, listener, deadlineNanos);
        if (live_.size() + queued_.size() >= MAX_LIVE) {
            ticket.failed(MAX_LIVE + " questions already waiting on " + describe());
            return ticket;
        }

        if (ready_) {
            write(ticket);
            channel_.flush();
        } else {
            queued_.add(ticket);
            connect();
        }

        return ticket;
    }

    private void connect() {
        if (channel_ != null) {
            return;
        }

        final Connection connection = new Connection();
        final ChannelFuture connected = new Bootstrap()
                .group(loop_.getLoop())
                .channel(loop_.getSocketChannel())
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(
                            final SocketChannel channel) {
                        // The name goes as SNI and is what the certificate must be for; the
                        // connection itself is to the server's address.
                        final SslHandler ssl = sslContext_.newHandler(channel.alloc(), tlsName_, server_.getPort());
                        ssl.setHandshakeTimeoutMillis(HANDSHAKE_TIMEOUT_MILLIS);
                        channel.pipeline().addLast(
                                ssl,
                                new IdleStateHandler(0, 0, IDLE_SECONDS),
                                new TcpDnsQueryEncoder(),
                                new LengthFieldBasedFrameDecoder(MAX_TCP_FRAME, 0, LENGTH_FIELD, 0, LENGTH_FIELD),
                                connection);
                    }
                })
                .connect(server_);
        channel_ = connected.channel();
        ready_ = false;
        answered_ = false;
        // On the loop: when the socket can't even be made (out of file descriptors, say), Netty
        // fails the connect on its global executor's thread instead.
        connected.addListener((ChannelFuture future) -> loop_.execute(() -> {
            if (!future.isSuccess() && future.channel() == channel_) {
                couldNotConnect("couldn't connect to " + describe() + ": " + future.cause().getMessage());
            }
        }));
    }

    private void write(
            final Ticket ticket) {
        int id = random_.nextInt(MAX_ID);
        while (live_.containsKey(id) || abandoned_.contains(id)) {
            id = random_.nextInt(MAX_ID);
        }

        ticket.id_ = id;
        ticket.afterAnswer_ = answered_;
        live_.put(id, ticket);
        channel_.write(ticket.question_.fill(new DefaultDnsQuery(id)));
    }

    /**
     * The connection or its handshake failed: everything waiting fails with it, and the next
     * question tries afresh.
     */
    private void couldNotConnect(
            final String reason) {
        stats_.connectFailed();
        final long now = System.nanoTime();
        if (now - lastWarnNanos_ >= WARN_EVERY_NANOS) {
            lastWarnNanos_ = now;
            LOG.warn("DNS over TLS: {}", reason);
        }

        final Channel channel = channel_;
        reset();
        failAll(reason);
        if (channel != null) {
            channel.close();
        }
    }

    private void reset() {
        channel_ = null;
        ready_ = false;
        answered_ = false;
        abandoned_.clear();
    }

    private void failAll(
            final String reason) {
        final List<Ticket> waiting = ImmutableList.<Ticket>builder()
                .addAll(queued_)
                .addAll(live_.values())
                .build();
        queued_.clear();
        live_.clear();
        waiting.forEach(t -> t.failed(reason));
    }

    private String describe() {
        return server_.getAddress().getHostAddress() + ":" + server_.getPort() + " (" + tlsName_ + ")";
    }

    /**
     * One connection's events. Events from a connection that has since been replaced are ignored.
     */
    private final class Connection extends SimpleChannelInboundHandler<ByteBuf> {

        @Override
        public void userEventTriggered(
                final ChannelHandlerContext ctx,
                final Object event) {
            if (!isCurrent(ctx)) {
                return;
            }

            if (event instanceof SslHandshakeCompletionEvent handshake) {
                if (!handshake.isSuccess()) {
                    couldNotConnect("TLS with " + describe() + " failed: " + handshake.cause().getMessage());
                    return;
                }

                ready_ = true;
                stats_.connected();
                final List<Ticket> queued = ImmutableList.copyOf(queued_);
                queued_.clear();
                queued.forEach(TlsConnection.this::write);

                ctx.flush();
            } else if (event instanceof IdleStateEvent && live_.isEmpty() && queued_.isEmpty()) {
                // Forgotten before it's closed, so a question asked meanwhile gets a new connection.
                reset();
                ctx.close();
            }
        }

        @Override
        protected void channelRead0(
                final ChannelHandlerContext ctx,
                final ByteBuf frame) {
            if (!isCurrent(ctx)) {
                return;
            }

            final Message response;
            try {
                response = Message.parse(ByteBufUtil.getBytes(frame));
            } catch (final DnsWireException e) {
                stats_.rejected();
                return;
            }

            final Ticket ticket = live_.remove(response.id());
            if (ticket == null) {
                if (!abandoned_.remove(response.id())) {
                    stats_.rejected();
                }

                return;
            }

            if (!ticket.question_.isAnsweredBy(response, ticket.id_)) {
                // Only this question fails: the others on the connection are fine.
                stats_.rejected();
                ticket.failed("an answer from " + describe() + " that doesn't match the question");
                return;
            }

            answered_ = true;
            ticket.answered(response);
        }

        @Override
        public void channelInactive(
                final ChannelHandlerContext ctx) {
            if (!isCurrent(ctx)) {
                return;
            }

            if (!ready_) {
                couldNotConnect("connection to " + describe() + " closed before TLS was set up");
                return;
            }

            // The server may close an idle connection just as a question goes out on it: ask
            // those again, once, on a new connection, if they still have time.
            final long now = System.nanoTime();
            final List<Ticket> live = ImmutableList.copyOf(live_.values());
            reset();
            live_.clear();
            for (final Ticket ticket : live) {
                if (ticket.afterAnswer_ && !ticket.retried_ && now < ticket.deadlineNanos_) {
                    ticket.retried_ = true;
                    ticket.id_ = -1;
                    queued_.add(ticket);
                } else {
                    ticket.failed("connection to " + describe() + " closed before it answered");
                }
            }

            if (!queued_.isEmpty()) {
                connect();
            }
        }

        @Override
        public void exceptionCaught(
                final ChannelHandlerContext ctx,
                final Throwable cause) {
            // A handshake failure arrives as its event too; anything else ends the connection,
            // and channelInactive deals with what was waiting.
            LOG.debug("DNS over TLS with {}: {}", describe(), cause.toString());
            ctx.close();
        }

        private boolean isCurrent(
                final ChannelHandlerContext ctx) {
            return ctx.channel() == channel_;
        }

    }

}
