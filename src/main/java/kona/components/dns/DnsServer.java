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

package kona.components.dns;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import curacao.components.CuracaoComponent;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.epoll.EpollChannelOption;
import io.netty.channel.socket.DatagramChannel;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.dns.resolve.Resolver;
import kona.engine.dns.server.TcpFrontend;
import kona.engine.dns.server.UdpFrontend;
import kona.engine.dns.upstream.Forwarder;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.metrics.UpstreamMeter;
import kona.engine.state.StateFile;
import kona.exceptions.KonaException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The DNS server: one Netty event loop with the UDP and TCP listeners on {@code kona.dns.bind}, the
 * {@link Resolver} with its cache, and the {@link Forwarder} to the upstream servers. Sockets bind
 * in the constructor, so a port that's taken fails startup; everything stops in
 * {@link #destroy()}.
 *
 * <p>The hosts file is read before the listeners open, then checked every
 * {@code kona.hosts.reload-interval} on a thread of its own and read again when it changes, so an
 * edit to {@code /etc/hosts} applies within seconds, without a restart (dnsmasq needed a SIGHUP).
 *
 * <p>Everything DNS is confined to the loop's thread; the HTTP API reads it through {@link #call}.
 */
@Component
public final class DnsServer implements CuracaoComponent {

    private static final Logger LOG = LoggerFactory.getLogger(DnsServer.class);

    private static final long CALL_TIMEOUT_MILLIS = 5_000L;
    private static final int TCP_BACKLOG = 128;
    private static final int PRIVILEGED_PORTS = 1024;
    private static final int MAX_DATAGRAM = 0xFFFF;
    private static final int QUERY_SLOT = 4096;
    private static final int RECEIVE_BATCH = 16;
    private static final int SOCKET_BUFFER_BYTES = 1024 * 1024;

    private final DnsConfig config_;
    private final NettyLoop loop_;
    private final Forwarder forwarder_;
    private final ResponseCache cache_;
    private final QueryLog log_;
    private final RateMeter rate_;
    private final UpstreamMeter upstreamMeter_;
    private final ClientHistory clients_;
    private final Resolver resolver_;
    private final TcpFrontend tcpFrontend_;
    private final Channel udp_;
    private final Channel tcp_;
    private final ScheduledExecutorService background_;
    private final Path stateDir_;
    private final Instant startedAt_;

    private volatile HostsFile hostsFile_;

    /**
     * The hosts file as last read.
     *
     * <p>{@code hosts}: what it holds. {@code readAt}: when it was read. {@code millis}: how long
     * reading it took. {@code modified}: its modification time then, or null if it didn't exist.
     * {@code size}: its size then. {@code error}: why it couldn't be read, or null.
     */
    public record HostsFile(
            EtcHosts hosts,
            Instant readAt,
            long millis,
            Instant modified,
            long size,
            String error) {

    }

    @Injectable
    public DnsServer(
            final DnsConfig config) {
        startedAt_ = Instant.now();

        config_ = config;
        loop_ = new NettyLoop("kona-dns", config.isNativeTransport());
        if (config.isNativeTransport() && !loop_.isNativeTransport()) {
            LOG.info("Sockets use NIO: the native epoll transport is not available here ({})",
                    String.valueOf(NettyLoop.getNativeTransportUnavailability()));
        } else {
            LOG.info("Sockets use the {} transport", getTransport());
        }

        try {
            hostsFile_ = read(config.getHostsFile());
            upstreamMeter_ = new UpstreamMeter(config.getUpstreams(), NettyLoop.now());
            final long upstreamTimeoutMillis = config.getUpstreamTimeout().toMillis();
            final String tlsName = config.getUpstreamTlsName().orElse(null);
            forwarder_ = new Forwarder(loop_, config.getUpstreams(), upstreamTimeoutMillis, tlsName, upstreamMeter_);
            cache_ = newCache(config);
            log_ = new QueryLog(config.getQueryLogSize());
            rate_ = new RateMeter(NettyLoop.now());
            clients_ = new ClientHistory();
            stateDir_ = config.getStateDir();

            final long hostsTtl = config.getHostsTtl().toSeconds();
            resolver_ = new Resolver(config.getRules(), hostsTtl,
                    config.getUpstreamMaxPending(), config.getAllow(), config.getClientSubnetFrom(), forwarder_, cache_,
                    log_, rate_, clients_,
                    hostsFile_.hosts());
            // What was kept from before a restart, before anyone is answered.
            restore();

            final UdpFrontend udpFrontend = new UdpFrontend(resolver_);
            final long tcpIdleTimeoutMillis = config.getTcpIdleTimeout().toMillis();
            tcpFrontend_ = new TcpFrontend(resolver_, tcpIdleTimeoutMillis, config.getTcpMaxConnections());

            final Bootstrap udp = new Bootstrap()
                    .group(loop_.getLoop())
                    .channel(loop_.getDatagramChannel())
                    .option(ChannelOption.SO_RCVBUF, SOCKET_BUFFER_BYTES)
                    .option(ChannelOption.SO_SNDBUF, SOCKET_BUFFER_BYTES);
            if (loop_.isNativeTransport()) {
                // Up to RECEIVE_BATCH queries per recvmmsg, each in a slot
                // of QUERY_SLOT bytes (recvmmsg truncates what doesn't fit a slot; no query comes
                // near it).
                udp.option(EpollChannelOption.MAX_DATAGRAM_PAYLOAD_SIZE, QUERY_SLOT)
                        .option(ChannelOption.RECVBUF_ALLOCATOR,
                                new FixedRecvByteBufAllocator(QUERY_SLOT * RECEIVE_BATCH));
            } else {
                // Netty reads into 2 KB by default and would cut a larger datagram short.
                udp.option(ChannelOption.RECVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(MAX_DATAGRAM));
            }

            final ChannelFuture udpBound = udp
                    .handler(new ChannelInitializer<DatagramChannel>() {
                        @Override
                        protected void initChannel(
                                final DatagramChannel channel) {
                            udpFrontend.addTo(channel.pipeline());
                        }
                    })
                    .bind(config.getBind())
                    .awaitUninterruptibly();
            udp_ = bind("UDP", udpBound);
            tcp_ = bind("TCP", new ServerBootstrap()
                    .group(loop_.getGroup())
                    .channel(loop_.getServerSocketChannel())
                    .option(ChannelOption.SO_BACKLOG, TCP_BACKLOG)
                    .childHandler(tcpFrontend_)
                    .bind(config.getBind())
                    .awaitUninterruptibly());
        } catch (final RuntimeException e) {
            loop_.shutdown();
            throw e;
        }

        // Re-reads the hosts file when it changes, and saves the state: one thread for both.
        background_ = Executors.newSingleThreadScheduledExecutor(new ThreadFactoryBuilder()
                .setNameFormat("kona-background")
                .setDaemon(true)
                .build());
        final Duration interval = config.getHostsReloadInterval();
        if (!interval.isZero() && !interval.isNegative()) {
            background_.scheduleWithFixedDelay(this::reloadIfChanged, interval.toMillis(), interval.toMillis(),
                    TimeUnit.MILLISECONDS);
        }

        if (stateDir_ != null) {
            final long every = config.getStateSaveInterval().toMillis();
            background_.scheduleWithFixedDelay(this::save, every, every, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public void initialize() {
        final String how = config_.getUpstreamTlsName().map(name -> " over TLS (" + name + ")").orElse(" in plain DNS");
        LOG.info("Answering DNS on {} (UDP) and {} (TCP), with {}; forwarding to {}{}", getUdpAddress(),
                getTcpAddress(), loop_.getTransport(), config_.getUpstreams(), how);
    }

    /**
     * Runs {@code task} on the DNS loop and waits for it: how the HTTP API reads the resolver, its
     * cache and its log consistently.
     */
    public <T> T call(
            final Callable<T> task) throws Exception {
        return loop_.call(task, CALL_TIMEOUT_MILLIS);
    }

    public InetSocketAddress getUdpAddress() {
        return (InetSocketAddress) udp_.localAddress();
    }

    public InetSocketAddress getTcpAddress() {
        return (InetSocketAddress) tcp_.localAddress();
    }

    /**
     * The socket transport in use: "nio", or epoll and how the UDP listener batches.
     */
    public String getTransport() {
        return loop_.isNativeTransport() ? "epoll (recvmmsg, sendmmsg)" : loop_.getTransport();
    }

    public Instant getStartedAt() {
        return startedAt_;
    }

    public HostsFile getHostsFile() {
        return hostsFile_;
    }

    public DnsConfig getConfig() {
        return config_;
    }

    /**
     * Loop confined: use only inside {@link #call}.
     */
    public Resolver getResolver() {
        return resolver_;
    }

    /**
     * Loop confined: use only inside {@link #call}.
     */
    public ResponseCache getCache() {
        return cache_;
    }

    /**
     * Loop confined: use only inside {@link #call}.
     */
    public QueryLog getLog() {
        return log_;
    }

    /**
     * Loop confined: use only inside {@link #call}.
     */
    public UpstreamMeter getUpstreamMeter() {
        return upstreamMeter_;
    }

    public RateMeter getRate() {
        return rate_;
    }

    /**
     * Loop confined: use only inside {@link #call}.
     */
    public ClientHistory getClients() {
        return clients_;
    }

    /**
     * Loop confined: use only inside {@link #call}.
     */
    public Forwarder getForwarder() {
        return forwarder_;
    }

    /**
     * Loop confined: use only inside {@link #call}.
     */
    public TcpFrontend getTcpFrontend() {
        return tcpFrontend_;
    }

    public List<InetSocketAddress> getUpstreams() {
        return config_.getUpstreams();
    }

    @Override
    public void destroy() throws Exception {
        try {
            loop_.call(() -> {
                udp_.close();
                tcp_.close();
                return null;
            }, CALL_TIMEOUT_MILLIS);
            // Let a save under way finish, then save what's there now, once nothing more is asked.
            background_.shutdown();
            background_.awaitTermination(CALL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            save();
        } finally {
            background_.shutdownNow();
            loop_.shutdown();
        }
    }

    private Channel bind(
            final String what,
            final ChannelFuture bound) {
        if (!bound.isSuccess()) {
            final Throwable cause = bound.cause();
            throw new KonaException("Couldn't listen for DNS over " + what + " on " + config_.getBind()
                    + (config_.getBind().getPort() < PRIVILEGED_PORTS ? " (ports below 1024 need root or "
                            + "CAP_NET_BIND_SERVICE)" : ""),
                    cause instanceof Exception exception ? exception : new IllegalStateException(cause));
        }

        return bound.channel();
    }

    /**
     * Reads the hosts file. A missing or unreadable file leaves an empty one, and Kona carries on
     * forwarding everything: a broken hosts file mustn't take DNS down for the house.
     */
    private static ResponseCache newCache(
            final DnsConfig config) {
        final long minTtl = config.getCacheMinTtl().toSeconds();
        final long maxTtl = config.getCacheMaxTtl().toSeconds();
        final long noRecordsMinTtl = config.getCacheNoRecordsMinTtl().toSeconds();
        final long notFoundMinTtl = config.getCacheNotFoundMinTtl().toSeconds();
        final long noRecordsWithoutSoaTtl = config.getCacheNoRecordsWithoutSoaTtl().toSeconds();
        final long staleMillis = config.getCacheStale().toMillis();

        return new ResponseCache(config.getCacheSize(), minTtl, maxTtl, config.isCacheNegative(), noRecordsMinTtl,
                notFoundMinTtl, noRecordsWithoutSoaTtl, staleMillis, config.isCacheServeExpired(),
                config.isCachePrefetch());
    }

    private static HostsFile read(
            final Path path) {
        final long start = System.nanoTime();
        try {
            final BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            final EtcHosts hosts = EtcHosts.load(path);
            final long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            final EtcHosts.Stats stats = hosts.stats();
            final String skipped = stats.skippedLines() + stats.skippedNames() == 0 ? ""
                    : "; skipped " + stats.skippedLines() + " lines and " + stats.skippedNames() + " names";
            LOG.info("Read {} names ({} blocked) from {} in {} ms{}", stats.names(), stats.blockedNames(), path,
                    millis, skipped);
            final Instant modified = attributes.lastModifiedTime().toInstant();
            return new HostsFile(hosts, Instant.now(), millis, modified, attributes.size(), null);
        } catch (final NoSuchFileException e) {
            LOG.warn("No hosts file at {}: forwarding every query", path);
            return new HostsFile(EtcHosts.empty(path.toString()), Instant.now(), 0L, null, 0L, "doesn't exist");
        } catch (final IOException e) {
            LOG.error("Couldn't read the hosts file {}: forwarding every query", path, e);
            return new HostsFile(EtcHosts.empty(path.toString()), Instant.now(), 0L, null, 0L, e.getMessage());
        }
    }

    private void reloadIfChanged() {
        try {
            final Path path = config_.getHostsFile();
            Instant modified = null;
            long size = 0L;
            if (Files.exists(path)) {
                final BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
                modified = attributes.lastModifiedTime().toInstant();
                size = attributes.size();
            }

            final HostsFile current = hostsFile_;
            if (Objects.equals(modified, current.modified()) && size == current.size()) {
                return;
            }

            final HostsFile reread = read(path);
            hostsFile_ = reread;
            loop_.execute(() -> resolver_.setHosts(reread.hosts()));
        } catch (final IOException | RuntimeException e) {
            LOG.error("Failed to check the hosts file for changes", e);
        }
    }

    /**
     * Puts back the cache, the last 24 hours, the clients and the query log, if kept, each aged by
     * the time since they were saved. Anything wrong with what was kept, and Kona starts afresh.
     */
    private void restore() {
        if (stateDir_ == null) {
            return;
        }

        final long started = System.nanoTime();
        try {
            final Optional<StateFile.Snapshot> saved = StateFile.read(stateDir_);
            if (saved.isEmpty()) {
                LOG.info("Nothing kept in {}: starting afresh", stateDir_);
                return;
            }

            final StateFile.Snapshot state = saved.get();
            final Instant now = Instant.now();
            final long downMillis = Math.max(0L, Duration.between(state.savedAt(), now).toMillis());
            final long elapsedMinutes = elapsed(state.savedAt(), now, RateMeter.MINUTE_MILLIS);
            final long elapsedQuarters = elapsed(state.savedAt(), now, ClientHistory.QUARTER_MILLIS);
            final int answers = loop_.call(() -> {
                final long at = NettyLoop.now();
                final int restored = cache_.restore(state.cache(), at, downMillis);
                rate_.restore(state.day(), at, elapsedMinutes);
                upstreamMeter_.restore(state.upstreams(), at, elapsedMinutes);
                clients_.restore(state.clients(), at, elapsedQuarters);
                log_.restore(state.queries());

                return restored;
            }, CALL_TIMEOUT_MILLIS);
            final String kept = String.format(Locale.US, "%.1f s", downMillis / 1_000.0);
            LOG.info("Restored {} cached answers, {} clients, {} queries and the last 24 hours from {}, kept {} ago,"
                    + " in {} ms", answers, state.clients().size(), state.queries().size(), stateDir_, kept,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        } catch (final Exception e) {
            LOG.warn("Couldn't restore what was kept in {} ({}): starting afresh", stateDir_, e.toString());
        }
    }

    /**
     * Saves the cache, the last 24 hours, the clients and the query log, if they're kept: copied on
     * the event loop, written here.
     */
    private synchronized void save() {
        if (stateDir_ == null) {
            return;
        }

        try {
            final StateFile.Snapshot state = loop_.call(() -> {
                final long at = NettyLoop.now();
                return new StateFile.Snapshot(Instant.now(), cache_.save(at), rate_.day(at),
                        upstreamMeter_.day(at), clients_.snapshots(at), log_.all());
            }, CALL_TIMEOUT_MILLIS);
            StateFile.write(stateDir_, state);
        } catch (final Exception e) {
            LOG.warn("Couldn't save to {}: {}", stateDir_, e.toString());
        }
    }

    private static long elapsed(
            final Instant then,
            final Instant now,
            final long bucketMillis) {
        return Math.max(0L, Math.floorDiv(now.toEpochMilli(), bucketMillis) - Math.floorDiv(then.toEpochMilli(),
                bucketMillis));
    }

}
