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

package kona.engine.dns.loop;

import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollDatagramChannel;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.epoll.EpollServerSocketChannel;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.ServerSocketChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.concurrent.DefaultThreadFactory;

import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

/**
 * Kona's one event loop, as in Espresso: a single-threaded Netty {@link EventLoopGroup}. Every
 * channel (the UDP and TCP listeners, each client's TCP connection, and every socket to an
 * upstream server) is registered on it, and every timer runs on it, so the resolver, its cache
 * and the query log are confined to one thread and need no locks.
 *
 * <p>On 64-bit Linux it uses Netty's native epoll transport; elsewhere (macOS, or a 32-bit JVM,
 * for which Netty ships no epoll), or when {@code nativeTransport} is off, NIO. Channels must be
 * of the loop's transport: {@link #getDatagramChannel()}, {@link #getSocketChannel()} and
 * {@link #getServerSocketChannel()}.
 */
public final class NettyLoop {

    private static final long SHUTDOWN_QUIET_MILLIS = 0L;
    private static final long SHUTDOWN_TIMEOUT_MILLIS = 2_000L;

    private final boolean epoll_;
    private final EventLoopGroup group_;
    private final EventLoop loop_;

    /**
     * Starts the loop's one thread.
     *
     * @param threadName the loop thread's name
     * @param nativeTransport whether to use epoll where it is available
     */
    public NettyLoop(
            final String threadName,
            final boolean nativeTransport) {
        epoll_ = nativeTransport && Epoll.isAvailable();
        final IoHandlerFactory io = epoll_ ? EpollIoHandler.newFactory() : NioIoHandler.newFactory();
        group_ = new MultiThreadIoEventLoopGroup(1, new DefaultThreadFactory(threadName, true), io);
        loop_ = group_.next();
    }

    /**
     * "epoll" or "nio".
     */
    public String getTransport() {
        return epoll_ ? "epoll" : "nio";
    }

    /**
     * Whether the loop runs on epoll, so the UDP listener can receive with {@code recvmmsg}.
     */
    public boolean isNativeTransport() {
        return epoll_;
    }

    /**
     * Why epoll is not available here, for the log; null when it is.
     */
    public static Throwable getNativeTransportUnavailability() {
        return Epoll.unavailabilityCause();
    }

    public Class<? extends DatagramChannel> getDatagramChannel() {
        return epoll_ ? EpollDatagramChannel.class : NioDatagramChannel.class;
    }

    public Class<? extends SocketChannel> getSocketChannel() {
        return epoll_ ? EpollSocketChannel.class : NioSocketChannel.class;
    }

    public Class<? extends ServerSocketChannel> getServerSocketChannel() {
        return epoll_ ? EpollServerSocketChannel.class : NioServerSocketChannel.class;
    }

    public EventLoopGroup getGroup() {
        return group_;
    }

    public EventLoop getLoop() {
        return loop_;
    }

    public boolean inEventLoop() {
        return loop_.inEventLoop();
    }

    /**
     * Monotonic milliseconds, the clock every timer and age on the loop is measured with.
     */
    public static long now() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    public void execute(
            final Runnable task) {
        loop_.execute(task);
    }

    public void schedule(
            final Runnable task,
            final long delayMillis) {
        loop_.schedule(task, Math.max(0L, delayMillis), TimeUnit.MILLISECONDS);
    }

    /**
     * Runs {@code task} on the loop and waits for its result: how other threads (the HTTP API)
     * read loop state consistently.
     */
    public <T> T call(
            final Callable<T> task,
            final long timeoutMillis) throws Exception {
        return loop_.submit(task).get(timeoutMillis, TimeUnit.MILLISECONDS);
    }

    public void shutdown() {
        group_.shutdownGracefully(SHUTDOWN_QUIET_MILLIS, SHUTDOWN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .syncUninterruptibly();
    }

}
