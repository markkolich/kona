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

import com.google.common.collect.Lists;
import com.google.common.collect.Sets;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.DatagramPacket;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.dns.DatagramDnsQuery;
import io.netty.handler.codec.dns.DatagramDnsQueryEncoder;
import io.netty.handler.codec.dns.DefaultDnsQuery;
import io.netty.handler.codec.dns.TcpDnsQueryEncoder;
import kona.engine.dns.DnsWireException;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Resolver;
import kona.engine.metrics.UpstreamMeter;

import javax.annotation.Nullable;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * One question for {@link Forwarder}, from its UDP socket (or its TLS connections) to the answer
 * the resolver gets: asked of every server at once, the first good answer used, a truncated one
 * asked again over TCP, and the other servers still listened for until the timeout, only to time
 * them.
 *
 * <p>Confined to the event loop.
 */
/* package */ final class Exchange extends SimpleChannelInboundHandler<DatagramPacket> {

    private static final int MAX_DATAGRAM = 0xFFFF;
    private static final int MAX_TCP_FRAME = 0xFFFF + 2;
    private static final int LENGTH_FIELD = 2;
    private static final long NANOS_PER_MICRO = 1_000L;

    private final NettyLoop loop_;
    private final List<InetSocketAddress> servers_;
    private final InetSocketAddress localAddress_;
    private final long timeoutMillis_;
    private final Map<InetSocketAddress, Forwarder.ServerStats> stats_;
    private final Map<InetSocketAddress, Integer> index_;
    private final UpstreamMeter meter_;
    private final Map<InetSocketAddress, TlsConnection> tls_;
    private final Forwarder.Question question_;
    private final Resolver.Upstream.Callback callback_;
    private final int id_;
    private final Set<InetSocketAddress> outstanding_;
    private final List<TlsConnection.Ticket> tickets_;
    private final long startNanos_;

    private Channel udp_;
    private Channel tcp_;
    private Message fallback_;
    private InetSocketAddress fallbackServer_;
    private boolean done_;

    /**
     * {@code question} for {@code forwarder}'s servers, asked with the ID {@code id}, its outcome
     * for {@code callback}.
     */
    /* package */ Exchange(
            final Forwarder forwarder,
            final Forwarder.Question question,
            final Resolver.Upstream.Callback callback,
            final int id) {
        outstanding_ = Sets.newHashSet();
        tickets_ = Lists.newArrayList();
        startNanos_ = System.nanoTime();

        loop_ = forwarder.getLoop();
        servers_ = forwarder.getServers();
        localAddress_ = forwarder.getLocalAddress();
        timeoutMillis_ = forwarder.getTimeoutMillis();
        stats_ = forwarder.getServerStats();
        index_ = forwarder.getServerIndex();
        meter_ = forwarder.getMeter();
        tls_ = forwarder.getTlsConnections();
        question_ = question;
        callback_ = callback;
        id_ = id;
    }

    @Override
    protected void channelRead0(
            final ChannelHandlerContext ctx,
            final DatagramPacket packet) {
        final InetSocketAddress server = packet.sender();
        final Forwarder.ServerStats stats = stats_.get(server);
        if (stats == null || !outstanding_.contains(server)) {
            return;
        }

        final Message response = read(packet.content(), stats);
        if (response == null) {
            return;
        }

        outstanding_.remove(server);
        heard(server, response);
        if (done_) {
            late(server, response);
            return;
        }

        if (response.isTruncated()) {
            stats.retriedOverTcp();
            askOverTcp(server);
            return;
        }

        accept(response, server);
    }

    /* package */ void start() {
        loop_.schedule(this::timedOut, timeoutMillis_);
        if (!tls_.isEmpty()) {
            askOverTls();
            return;
        }

        final Exchange exchange = this;
        new Bootstrap()
                .group(loop_.getLoop())
                .channel(loop_.getDatagramChannel())
                // Netty's datagram channels read into 2 KB by default, which cuts a large
                // answer short: room for any UDP datagram.
                .option(ChannelOption.RECVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(MAX_DATAGRAM))
                .handler(new ChannelInitializer<DatagramChannel>() {
                    @Override
                    protected void initChannel(
                            final DatagramChannel channel) {
                        channel.pipeline().addLast(new DatagramDnsQueryEncoder(), exchange);
                    }
                })
                .bind(localAddress_)
                // A channel that failed to register calls back on Netty's global executor, not
                // the loop: back to the loop, where the exchange's state lives.
                .addListener((ChannelFuture bound) -> loop_.execute(() -> bound(bound)));
    }

    /**
     * The answer to the question asked again over TCP of {@code server}: used, whatever it says,
     * unless it can't be read or isn't to the question.
     */
    /* package */ void answeredOverTcp(
            final InetSocketAddress server,
            final ByteBuf frame) {
        final Message response = read(frame, stats_.get(server));
        if (response == null) {
            fail("an unusable answer over TCP from " + server.getAddress().getHostAddress());
            return;
        }

        if (isError(response)) {
            stats_.get(server).errored();
        }

        succeed(response, server);
    }

    /* package */ void fail(
            final String reason) {
        if (done_) {
            return;
        }

        done_ = true;
        close();
        callback_.failed(reason);
    }

    private void bound(
            final ChannelFuture bound) {
        if (!bound.isSuccess()) {
            fail("couldn't open a socket: " + bound.cause().getMessage());
            return;
        }

        udp_ = bound.channel();
        if (done_) {
            udp_.close();
            return;
        }

        for (final InetSocketAddress server : servers_) {
            outstanding_.add(server);
            stats_.get(server).sent();
            udp_.write(question_.fill(new DatagramDnsQuery(null, server, id_)));
        }

        udp_.flush();
    }

    /**
     * An answer from {@code server}, just no longer outstanding: timed, for its stats and the
     * meter. An error answer counts as a failure, not a response time.
     */
    private void heard(
            final InetSocketAddress server,
            final Message response) {
        final long micros = elapsedMicros();
        stats_.get(server).answered(micros);
        if (isError(response)) {
            meter_.failed(index_.get(server), NettyLoop.now());
        } else {
            meter_.answered(index_.get(server), NettyLoop.now(), micros);
        }
    }

    /**
     * An answer that came after another server's was used: only counted, and once every server
     * has answered, nothing more is waited for.
     */
    private void late(
            final InetSocketAddress server,
            final Message response) {
        if (isError(response)) {
            stats_.get(server).errored();
        }

        if (outstanding_.isEmpty()) {
            close();
        }
    }

    /**
     * An answer to the question from {@code server}, no longer outstanding: used, unless it's an
     * error and another server may yet answer properly.
     */
    private void accept(
            final Message response,
            final InetSocketAddress server) {
        if (isError(response)) {
            stats_.get(server).errored();
            if (!outstanding_.isEmpty()) {
                fallback_ = response;
                fallbackServer_ = server;
                return;
            }
        }

        succeed(response, server);
    }

    private void askOverTls() {
        final long deadlineNanos = startNanos_ + TimeUnit.MILLISECONDS.toNanos(timeoutMillis_);
        for (final InetSocketAddress server : servers_) {
            outstanding_.add(server);
            stats_.get(server).sent();
        }

        for (final InetSocketAddress server : servers_) {
            if (done_) {
                // A server failed at once, and that was the end of it.
                return;
            }

            final TlsConnection connection = tls_.get(server);
            tickets_.add(connection.ask(question_, new TlsAnswer(server), deadlineNanos));
        }
    }

    /**
     * What one server said over TLS.
     */
    private final class TlsAnswer implements TlsConnection.Listener {

        private final InetSocketAddress server_;

        private TlsAnswer(
                final InetSocketAddress server) {
            server_ = server;
        }

        @Override
        public void answered(
                final Message response) {
            if (!outstanding_.remove(server_)) {
                return;
            }

            heard(server_, response);
            if (done_) {
                late(server_, response);
                return;
            }

            // Over TLS a truncated answer is just an answer: there's nothing bigger to ask for.
            accept(response, server_);
        }

        @Override
        public void failed(
                final String reason) {
            if (!outstanding_.remove(server_)) {
                return;
            }

            stats_.get(server_).errored();
            meter_.failed(index_.get(server_), NettyLoop.now());
            if (done_) {
                if (outstanding_.isEmpty()) {
                    close();
                }

                return;
            }

            if (!outstanding_.isEmpty()) {
                return;
            }

            if (fallback_ != null) {
                succeed(fallback_, fallbackServer_);
            } else {
                fail(reason);
            }
        }

    }

    @Nullable
    private Message read(
            final ByteBuf content,
            final Forwarder.ServerStats stats) {
        try {
            final Message response = Message.parse(ByteBufUtil.getBytes(content));
            if (question_.isAnsweredBy(response, id_)) {
                return response;
            }
        } catch (final DnsWireException e) {
            // Counted below.
        }

        stats.rejected();
        return null;
    }

    private void askOverTcp(
            final InetSocketAddress server) {
        // The other servers can't be heard once the socket is closed: they're no longer timed.
        outstanding_.clear();
        closeUdp();
        final long remaining = timeoutMillis_ - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos_);
        final Exchange exchange = this;
        new Bootstrap()
                .group(loop_.getLoop())
                .channel(loop_.getSocketChannel())
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) Math.max(1L, remaining))
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(
                            final SocketChannel channel) {
                        channel.pipeline().addLast(
                                new TcpDnsQueryEncoder(),
                                new LengthFieldBasedFrameDecoder(MAX_TCP_FRAME, 0, LENGTH_FIELD, 0, LENGTH_FIELD),
                                new TcpAnswer(exchange, server));
                    }
                })
                .connect(server)
                // As in start(): back to the loop, whichever thread calls back.
                .addListener((ChannelFuture connected) -> loop_.execute(() -> connected(connected, server)));
    }

    private void connected(
            final ChannelFuture connected,
            final InetSocketAddress server) {
        if (!connected.isSuccess()) {
            fail("couldn't connect over TCP to " + server.getAddress().getHostAddress());
            return;
        }

        tcp_ = connected.channel();
        if (done_) {
            tcp_.close();
            return;
        }

        tcp_.writeAndFlush(question_.fill(new DefaultDnsQuery(id_)));
    }

    /**
     * The time is up: whoever hasn't answered didn't in time, whether another server's answer
     * was used or not, and nothing more is waited for.
     */
    private void timedOut() {
        final long now = NettyLoop.now();
        for (final InetSocketAddress server : outstanding_) {
            stats_.get(server).timedOut();
            meter_.failed(index_.get(server), now);
        }

        outstanding_.clear();
        if (done_) {
            close();
        } else if (fallback_ != null) {
            succeed(fallback_, fallbackServer_);
        } else {
            fail("no answer from upstream in " + timeoutMillis_ + " ms");
        }
    }

    /**
     * Uses {@code response}. The servers that haven't answered yet are still listened for, to
     * time them, until they do or the time is up.
     */
    private void succeed(
            final Message response,
            final InetSocketAddress server) {
        if (done_) {
            return;
        }

        done_ = true;
        stats_.get(server).won();
        if (outstanding_.isEmpty()) {
            close();
        } else if (tcp_ != null) {
            tcp_.close();
        }

        callback_.answered(response, server);
    }

    private long elapsedMicros() {
        return (System.nanoTime() - startNanos_) / NANOS_PER_MICRO;
    }

    private void close() {
        closeUdp();
        if (tcp_ != null) {
            tcp_.close();
        }

        tickets_.forEach(TlsConnection.Ticket::abandon);
    }

    private void closeUdp() {
        if (udp_ != null) {
            udp_.close();
        }
    }

    private static boolean isError(
            final Message response) {
        return response.rcode() != Rcodes.NOERROR && response.rcode() != Rcodes.NXDOMAIN;
    }

}
