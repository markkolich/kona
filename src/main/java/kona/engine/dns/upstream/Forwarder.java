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

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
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
import io.netty.handler.codec.dns.DefaultDnsQuestion;
import io.netty.handler.codec.dns.DefaultDnsRawRecord;
import io.netty.handler.codec.dns.DnsQuery;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.handler.codec.dns.TcpDnsQueryEncoder;
import kona.engine.dns.DnsWireException;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Request;
import kona.engine.dns.resolve.Resolver;

import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Asks the upstream servers, as dnsmasq's all-servers did: each question goes to every server at
 * once, and the first good answer wins. An answer of SERVFAIL or REFUSED only wins if no other
 * server answers better in time. A truncated answer is asked again over TCP of the server that
 * sent it (RFC 7766).
 *
 * <p>Each question gets its own UDP socket, on a port the kernel picks at random, and a random
 * ID, so a forged answer has to guess both (RFC 5452); an answer must also come from a server
 * the question went to, and repeat the question. Answers are relayed as they came.
 *
 * <p>Confined to the event loop.
 */
public final class Forwarder implements Resolver.Upstream {

    /**
     * The EDNS payload size asked for upstream: the DNS Flag Day 2020 value, which fits any path
     * without IP fragmentation.
     */
    private static final long DO_BIT = 0x8000L;
    private static final int MAX_ID = 0x10000;
    private static final int MAX_DATAGRAM = 0xFFFF;
    private static final int MAX_TCP_FRAME = 0xFFFF + 2;
    private static final int LENGTH_FIELD = 2;
    private static final long NANOS_PER_MICRO = 1_000L;
    private static final String OPT_OWNER = ".";

    private final NettyLoop loop_;
    private final List<InetSocketAddress> servers_;
    private final long timeoutMillis_;
    private final SecureRandom random_ = new SecureRandom();
    private final Map<InetSocketAddress, ServerStats> stats_ = Maps.newLinkedHashMap();

    /**
     * One server's counts since startup.
     */
    public static final class ServerStats {

        private long sent_;
        private long won_;
        private long errors_;
        private long timeouts_;
        private long rejected_;
        private long tcp_;
        private long lastMicros_ = -1L;
        private double smoothedMicros_ = -1.0;

        /**
         * A copy, for other threads.
         *
         * @param server the server
         * @param sent questions sent to it
         * @param won its answers that were used
         * @param errors its SERVFAIL, REFUSED and other error answers
         * @param timeouts questions it didn't answer in time
         * @param rejected answers that weren't to the question asked, or couldn't be read
         * @param tcp questions asked again over TCP for a truncated answer
         * @param lastMicros its last answer's round trip, or -1
         * @param smoothedMicros its round trip, smoothed as TCP's SRTT is (1/8 new), or -1
         */
        public record Snapshot(
                InetSocketAddress server,
                long sent,
                long won,
                long errors,
                long timeouts,
                long rejected,
                long tcp,
                long lastMicros,
                long smoothedMicros) {

        }

        private void answered(
                final long micros) {
            lastMicros_ = micros;
            smoothedMicros_ = smoothedMicros_ < 0 ? micros : smoothedMicros_ + (micros - smoothedMicros_) / 8.0;
        }

        private Snapshot snapshot(
                final InetSocketAddress server) {
            return new Snapshot(server, sent_, won_, errors_, timeouts_, rejected_, tcp_, lastMicros_,
                    Math.round(smoothedMicros_));
        }

    }

    public Forwarder(
            final NettyLoop loop,
            final List<InetSocketAddress> servers,
            final long timeoutMillis) {
        loop_ = loop;
        servers_ = ImmutableList.copyOf(servers);
        timeoutMillis_ = timeoutMillis;
        for (final InetSocketAddress server : servers_) {
            stats_.put(server, new ServerStats());
        }
    }

    public List<InetSocketAddress> getServers() {
        return servers_;
    }

    public List<ServerStats.Snapshot> stats() {
        return stats_.entrySet().stream()
                .map(e -> e.getValue().snapshot(e.getKey()))
                .collect(ImmutableList.toImmutableList());
    }

    @Override
    public void forward(
            final String name,
            final int type,
            final int dnsClass,
            final boolean recursionDesired,
            final int z,
            final Request.Edns edns,
            final Callback callback) {
        new Exchange(new Question(name, type, dnsClass, recursionDesired, z, edns), callback).start();
    }

    private record Question(
            String name,
            int type,
            int dnsClass,
            boolean recursionDesired,
            int z,
            Request.Edns edns) {

        private <Q extends DnsQuery> Q fill(
                final Q query) {
            query.setRecursionDesired(recursionDesired);
            query.setZ(z);
            query.addRecord(DnsSection.QUESTION, new DefaultDnsQuestion(name + ".", DnsRecordType.valueOf(type),
                    dnsClass));
            if (edns != null) {
                // A fresh OPT record, not the client's: its options (a cookie for Kona, say) aren't
                // meant for the upstream, and its subnet option would tell it where the client is.
                query.addRecord(DnsSection.ADDITIONAL, new DefaultDnsRawRecord(OPT_OWNER, DnsRecordType.OPT,
                        Message.MAX_UDP_PAYLOAD, edns.dnssecOk() ? DO_BIT : 0L, Unpooled.EMPTY_BUFFER));
            }
            return query;
        }

        private boolean isAnsweredBy(
                final Message response,
                final int id) {
            return response.isResponse() && response.id() == id && response.question().name().equals(name)
                    && response.question().type() == type && response.question().dnsClass() == dnsClass;
        }

    }

    /**
     * One question, from its UDP socket to the answer the resolver gets.
     */
    private final class Exchange extends SimpleChannelInboundHandler<DatagramPacket> {

        private final Question question_;
        private final Callback callback_;
        private final int id_;
        private final Set<InetSocketAddress> outstanding_ = Sets.newHashSet();
        private final long startNanos_ = System.nanoTime();

        private Channel udp_;
        private Channel tcp_;
        private Message fallback_;
        private InetSocketAddress fallbackServer_;
        private boolean done_;

        private Exchange(
                final Question question,
                final Callback callback) {
            question_ = question;
            callback_ = callback;
            id_ = random_.nextInt(MAX_ID);
        }

        private void start() {
            loop_.schedule(this::timedOut, timeoutMillis_);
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
                    .bind(0)
                    .addListener((ChannelFuture bound) -> {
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
                            stats_.get(server).sent_++;
                            udp_.write(question_.fill(new DatagramDnsQuery(null, server, id_)));
                        }
                        udp_.flush();
                    });
        }

        @Override
        protected void channelRead0(
                final ChannelHandlerContext ctx,
                final DatagramPacket packet) {
            final InetSocketAddress server = packet.sender();
            final ServerStats stats = stats_.get(server);
            if (done_ || stats == null || !outstanding_.contains(server)) {
                return;
            }
            final Message response = read(packet.content(), stats);
            if (response == null) {
                return;
            }
            outstanding_.remove(server);
            stats.answered(elapsedMicros());
            if (response.isTruncated()) {
                stats.tcp_++;
                askOverTcp(server);
                return;
            }
            if (isError(response)) {
                stats.errors_++;
                if (!outstanding_.isEmpty()) {
                    // Another server may yet answer properly.
                    fallback_ = response;
                    fallbackServer_ = server;
                    return;
                }
            }
            succeed(response, server);
        }

        private Message read(
                final ByteBuf content,
                final ServerStats stats) {
            try {
                final Message response = Message.parse(ByteBufUtil.getBytes(content));
                if (question_.isAnsweredBy(response, id_)) {
                    return response;
                }
            } catch (final DnsWireException e) {
                // Counted below.
            }
            stats.rejected_++;
            return null;
        }

        private void askOverTcp(
                final InetSocketAddress server) {
            closeUdp();
            final long remaining = timeoutMillis_ - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos_);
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
                                    new TcpAnswer(server));
                        }
                    })
                    .connect(server)
                    .addListener((ChannelFuture connected) -> {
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
                    });
        }

        /**
         * The answer to the question asked again over TCP.
         */
        private final class TcpAnswer extends SimpleChannelInboundHandler<ByteBuf> {

            private final InetSocketAddress server_;

            private TcpAnswer(
                    final InetSocketAddress server) {
                server_ = server;
            }

            @Override
            protected void channelRead0(
                    final ChannelHandlerContext ctx,
                    final ByteBuf frame) {
                final Message response = read(frame, stats_.get(server_));
                if (response == null) {
                    fail("an unusable answer over TCP from " + server_.getAddress().getHostAddress());
                    return;
                }
                if (isError(response)) {
                    stats_.get(server_).errors_++;
                }
                succeed(response, server_);
            }

            @Override
            public void channelInactive(
                    final ChannelHandlerContext ctx) {
                fail("TCP connection to " + server_.getAddress().getHostAddress() + " closed without an answer");
            }

            @Override
            public void exceptionCaught(
                    final ChannelHandlerContext ctx,
                    final Throwable cause) {
                fail("TCP to " + server_.getAddress().getHostAddress() + " failed: " + cause.getMessage());
            }

        }

        private void timedOut() {
            if (done_) {
                return;
            }
            if (fallback_ != null) {
                succeed(fallback_, fallbackServer_);
                return;
            }
            for (final InetSocketAddress server : outstanding_) {
                stats_.get(server).timeouts_++;
            }
            fail("no answer from upstream in " + timeoutMillis_ + " ms");
        }

        private void succeed(
                final Message response,
                final InetSocketAddress server) {
            if (done_) {
                return;
            }
            done_ = true;
            stats_.get(server).won_++;
            close();
            callback_.answered(response, server);
        }

        private void fail(
                final String reason) {
            if (done_) {
                return;
            }
            done_ = true;
            close();
            callback_.failed(reason);
        }

        private long elapsedMicros() {
            return (System.nanoTime() - startNanos_) / NANOS_PER_MICRO;
        }

        private void close() {
            closeUdp();
            if (tcp_ != null) {
                tcp_.close();
            }
        }

        private void closeUdp() {
            if (udp_ != null) {
                udp_.close();
            }
        }

    }

    private static boolean isError(
            final Message response) {
        return response.rcode() != Rcodes.NOERROR && response.rcode() != Rcodes.NXDOMAIN;
    }

}
