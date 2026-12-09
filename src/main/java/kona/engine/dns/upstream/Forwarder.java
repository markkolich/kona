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
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import com.google.common.net.InetAddresses;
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
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslProvider;
import kona.engine.dns.DnsWireException;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Request;
import kona.engine.dns.resolve.Resolver;
import kona.engine.metrics.UpstreamMeter;

import javax.net.ssl.SSLException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Asks the upstream servers, as dnsmasq's all-servers did: each question goes to every server at
 * once, and the first good answer wins. An answer of SERVFAIL or REFUSED only wins if no other
 * server answers better in time. A truncated answer is asked again over TCP of the server that
 * sent it (RFC 7766). The other servers' answers are still waited for, up to the timeout, only to
 * time them ({@link UpstreamMeter}): a server that's slow or failing shows even while another
 * answers first.
 *
 * <p>Each question gets its own UDP socket, on a port the kernel picks at random, and a random
 * ID, so a forged answer has to guess both (RFC 5452); an answer must also come from a server
 * the question went to, and repeat the question. Answers are relayed as they came.
 *
 * <p>With a TLS name, every server is asked over TLS instead (DNS over TLS, RFC 7858), each on
 * one connection kept open ({@link TlsConnection}), its certificate checked for that name against
 * the JVM's trusted certificates. No question then goes out in the clear, and there's no UDP and
 * no truncation.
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
    private static final InetAddress LOOPBACK = InetAddresses.forString("127.0.0.1");

    private final NettyLoop loop_;
    private final List<InetSocketAddress> servers_;
    private final InetSocketAddress localAddress_;
    private final long timeoutMillis_;
    private final SecureRandom random_ = new SecureRandom();
    private final Map<InetSocketAddress, ServerStats> stats_ = Maps.newLinkedHashMap();
    private final Map<InetSocketAddress, Integer> index_ = Maps.newHashMap();
    private final UpstreamMeter meter_;
    private final String tlsName_;
    private final Map<InetSocketAddress, TlsConnection> tls_;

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
        private long connections_;
        private long connectFailures_;
        private long lastMicros_ = -1L;
        private double smoothedMicros_ = -1.0;

        /**
         * A copy, for other threads.
         *
         * @param server the server
         * @param sent questions sent to it
         * @param won its answers that were used
         * @param tlsName the name its certificate must have, over TLS; null for plain DNS
         * @param errors its SERVFAIL, REFUSED and other error answers, and over TLS, questions it
         *     couldn't answer because the connection failed
         * @param timeouts questions it didn't answer in time, whether another server's answer was
         *     used or not
         * @param rejected answers that weren't to the question asked, or couldn't be read
         * @param tcp questions asked again over TCP for a truncated answer
         * @param connections TLS connections set up with it
         * @param connectFailures TLS connections to it that failed to connect or set up (a bad
         *     certificate, say)
         * @param lastMicros its last answer's round trip, or -1
         * @param smoothedMicros its round trip, smoothed as TCP's SRTT is (1/8 new), or -1
         */
        public record Snapshot(
                InetSocketAddress server,
                String tlsName,
                long sent,
                long won,
                long errors,
                long timeouts,
                long rejected,
                long tcp,
                long connections,
                long connectFailures,
                long lastMicros,
                long smoothedMicros) {

        }

        private void answered(
                final long micros) {
            lastMicros_ = micros;
            smoothedMicros_ = smoothedMicros_ < 0 ? micros : smoothedMicros_ + (micros - smoothedMicros_) / 8.0;
        }

        /* package */ void rejected() {
            rejected_++;
        }

        /* package */ void connected() {
            connections_++;
        }

        /* package */ void connectFailed() {
            connectFailures_++;
        }

        private Snapshot snapshot(
                final InetSocketAddress server,
                final String tlsName) {
            return new Snapshot(server, tlsName, sent_, won_, errors_, timeouts_, rejected_, tcp_, connections_,
                    connectFailures_, lastMicros_, Math.round(smoothedMicros_));
        }

    }

    /**
     * Asks {@code servers}, giving up after {@code timeoutMillis}.
     *
     * @param tlsName with a name, every server is asked over TLS, its certificate checked for that
     *     name; null for plain DNS
     * @param meter where each server's answers and failures are counted, the servers numbered in
     *     {@code servers}' order
     */
    public Forwarder(
            final NettyLoop loop,
            final List<InetSocketAddress> servers,
            final long timeoutMillis,
            final String tlsName,
            final UpstreamMeter meter) {
        loop_ = loop;
        servers_ = ImmutableList.copyOf(servers);
        // Every server on 127.0.0.1 (a resolver on this machine, or the tests' fake ones): questions
        // go from a port of 127.0.0.1 too. A socket of every address can get a port that a socket of
        // 127.0.0.1 already has, on macOS, and the answer then goes to that one instead.
        final boolean loopback = servers_.stream()
                .allMatch(s -> s.getAddress() instanceof Inet4Address && s.getAddress().isLoopbackAddress());
        localAddress_ = new InetSocketAddress(loopback ? LOOPBACK : null, 0);
        timeoutMillis_ = timeoutMillis;
        tlsName_ = tlsName;
        meter_ = meter;
        for (final InetSocketAddress server : servers_) {
            stats_.put(server, new ServerStats());
            index_.putIfAbsent(server, index_.size());
        }
        if (tlsName == null) {
            tls_ = ImmutableMap.of();
        } else {
            final SslContext sslContext = clientContext();
            final ImmutableMap.Builder<InetSocketAddress, TlsConnection> tls = ImmutableMap.builder();
            for (final InetSocketAddress server : servers_) {
                tls.put(server, new TlsConnection(loop, server, tlsName, sslContext, stats_.get(server), random_));
            }
            tls_ = tls.build();
        }
    }

    /**
     * One context for every connection, so a new connection can resume an earlier TLS session. Its
     * trust is the JVM's own (its cacerts, or {@code javax.net.ssl.trustStore}), and the server's
     * certificate must be for the name asked for, as a browser checks a web site's.
     */
    private static SslContext clientContext() {
        try {
            return SslContextBuilder.forClient()
                    .sslProvider(SslProvider.JDK)
                    .protocols("TLSv1.3", "TLSv1.2")
                    .endpointIdentificationAlgorithm("HTTPS")
                    .build();
        } catch (final SSLException e) {
            throw new IllegalStateException("Couldn't set up TLS for the upstream servers", e);
        }
    }

    public List<InetSocketAddress> getServers() {
        return servers_;
    }

    /**
     * The name every server's TLS certificate must have; empty for plain DNS.
     */
    public Optional<String> getTlsName() {
        return Optional.ofNullable(tlsName_);
    }

    public List<ServerStats.Snapshot> stats() {
        return stats_.entrySet().stream()
                .map(e -> e.getValue().snapshot(e.getKey(), tlsName_))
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

    /* package */ record Question(
            String name,
            int type,
            int dnsClass,
            boolean recursionDesired,
            int z,
            Request.Edns edns) {

        /* package */ <Q extends DnsQuery> Q fill(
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

        /* package */ boolean isAnsweredBy(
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
        private final List<TlsConnection.Ticket> tickets_ = Lists.newArrayList();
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
                stats_.get(server).sent_++;
                udp_.write(question_.fill(new DatagramDnsQuery(null, server, id_)));
            }
            udp_.flush();
        }

        @Override
        protected void channelRead0(
                final ChannelHandlerContext ctx,
                final DatagramPacket packet) {
            final InetSocketAddress server = packet.sender();
            final ServerStats stats = stats_.get(server);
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
                stats.tcp_++;
                askOverTcp(server);
                return;
            }
            accept(response, server);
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
                stats_.get(server).errors_++;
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
                stats_.get(server).errors_++;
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
                stats_.get(server).sent_++;
            }
            for (final InetSocketAddress server : servers_) {
                if (done_) {
                    // A server failed at once, and that was the end of it.
                    return;
                }
                tickets_.add(tls_.get(server).ask(question_, new TlsAnswer(server), deadlineNanos));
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
                stats_.get(server_).errors_++;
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
            // The other servers can't be heard once the socket is closed: they're no longer timed.
            outstanding_.clear();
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

        /**
         * The time is up: whoever hasn't answered didn't in time, whether another server's answer
         * was used or not, and nothing more is waited for.
         */
        private void timedOut() {
            final long now = NettyLoop.now();
            for (final InetSocketAddress server : outstanding_) {
                stats_.get(server).timeouts_++;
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
            stats_.get(server).won_++;
            if (outstanding_.isEmpty()) {
                close();
            } else if (tcp_ != null) {
                tcp_.close();
            }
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
            tickets_.forEach(TlsConnection.Ticket::abandon);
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
