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
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Maps;
import com.google.common.net.InetAddresses;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.dns.DefaultDnsQuestion;
import io.netty.handler.codec.dns.DefaultDnsRawRecord;
import io.netty.handler.codec.dns.DnsQuery;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslProvider;
import kona.engine.dns.Message;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Request;
import kona.engine.dns.resolve.Resolver;
import kona.engine.metrics.UpstreamMeter;

import javax.annotation.Nullable;
import javax.net.ssl.SSLException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.google.common.base.Preconditions.checkNotNull;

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
    private static final String OPT_OWNER = ".";
    private static final InetAddress LOOPBACK = InetAddresses.forString("127.0.0.1");

    private final NettyLoop loop_;
    private final List<InetSocketAddress> servers_;
    private final InetSocketAddress localAddress_;
    private final long timeoutMillis_;
    private final SecureRandom random_;
    private final Map<InetSocketAddress, ServerStats> stats_;
    private final Map<InetSocketAddress, Integer> index_;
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
        private long lastMicros_;
        private double smoothedMicros_;

        public ServerStats() {
            lastMicros_ = -1L;
            smoothedMicros_ = -1.0;
        }

        /**
         * A copy, for other threads.
         *
         * <p>{@code sent}: questions sent to it. {@code won}: its answers that were used.
         * {@code tlsName}: the name its certificate must have, over TLS; null for plain DNS.
         * {@code errors}: its SERVFAIL, REFUSED and other error answers, and over TLS, questions it
         * couldn't answer because the connection failed. {@code timeouts}: questions it didn't
         * answer in time, whether another server's answer was used or not. {@code rejected}:
         * answers that weren't to the question asked, or couldn't be read. {@code tcp}: questions
         * asked again over TCP for a truncated answer. {@code connections}: TLS connections set up
         * with it. {@code connectFailures}: TLS connections to it that failed to connect or set up
         * (a bad certificate, say). {@code lastMicros}: its last answer's round trip, or -1.
         * {@code smoothedMicros}: its round trip, smoothed as TCP's SRTT is (1/8 new), or -1.
         */
        public record Snapshot(
                @Nullable InetSocketAddress server,
                @Nullable String tlsName,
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

        /* package */ void sent() {
            sent_++;
        }

        /* package */ void won() {
            won_++;
        }

        /* package */ void errored() {
            errors_++;
        }

        /* package */ void timedOut() {
            timeouts_++;
        }

        /* package */ void rejected() {
            rejected_++;
        }

        /* package */ void retriedOverTcp() {
            tcp_++;
        }

        /* package */ void connected() {
            connections_++;
        }

        /* package */ void connectFailed() {
            connectFailures_++;
        }

        /* package */ void answered(
                final long micros) {
            lastMicros_ = micros;
            smoothedMicros_ = smoothedMicros_ < 0 ? micros : smoothedMicros_ + (micros - smoothedMicros_) / 8.0;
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
     * <p>{@code tlsName}: with a name, every server is asked over TLS, its certificate checked for
     * that name; null for plain DNS. {@code meter}: where each server's answers and failures are
     * counted, the servers numbered in {@code servers}' order.
     */
    public Forwarder(
            final NettyLoop loop,
            final List<InetSocketAddress> servers,
            final long timeoutMillis,
            final String tlsName,
            final UpstreamMeter meter) {
        random_ = new SecureRandom();
        stats_ = Maps.newLinkedHashMap();
        index_ = Maps.newHashMap();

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
        new Exchange(this, new Question(name, type, dnsClass, recursionDesired, z, edns), callback,
                random_.nextInt(MAX_ID)).start();
    }

    /* package */ NettyLoop getLoop() {
        return loop_;
    }

    /**
     * The address each question's UDP socket binds: 127.0.0.1 when every server is on it, else
     * every address.
     */
    /* package */ InetSocketAddress getLocalAddress() {
        return localAddress_;
    }

    /* package */ long getTimeoutMillis() {
        return timeoutMillis_;
    }

    /* package */ Map<InetSocketAddress, ServerStats> getServerStats() {
        return stats_;
    }

    /**
     * Each server's number for {@link UpstreamMeter}: its place in the servers given.
     */
    /* package */ Map<InetSocketAddress, Integer> getServerIndex() {
        return index_;
    }

    /* package */ UpstreamMeter getMeter() {
        return meter_;
    }

    /**
     * Each server's TLS connection; empty for plain DNS.
     */
    /* package */ Map<InetSocketAddress, TlsConnection> getTlsConnections() {
        return tls_;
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

    /* package */ record Question(
            String name,
            int type,
            int dnsClass,
            boolean recursionDesired,
            int z,
            Request.Edns edns) {

        /* package */ Question {
            checkNotNull(name, "Name cannot be null.");
            checkNotNull(edns, "EDNS cannot be null.");
        }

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
            return response.isResponse() && response.id() == id && asks(response.question());
        }

        /**
         * Whether {@code question} is this one: an answer repeats the question it answers.
         */
        private boolean asks(
                final Message.Question question) {
            return question.name().equals(name) && question.type() == type && question.dnsClass() == dnsClass;
        }

    }

}
