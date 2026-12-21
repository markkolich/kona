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

package kona;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;

import javax.annotation.Nullable;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * An upstream DNS server for the tests, on UDP and TCP on the same port of 127.0.0.1: it answers
 * each query as {@link #setBehavior} says (which may be late, or never), and records every query it
 * gets. Answers are built byte by byte, with their names compressed to point at the question, as
 * real servers send them.
 *
 * <p>Made with a TLS context, its TCP port speaks DNS over TLS instead, and it records the name
 * each connection asked for (SNI).
 */
public final class FakeUpstream implements AutoCloseable {

    /**
     * How long {@link #awaitCount} waits for queries to be read.
     */
    private static final long AWAIT_MILLIS = 3_000L;
    private static final long AWAIT_POLL_MILLIS = 10L;

    /**
     * How many ports to try for one free on both UDP and TCP.
     */
    private static final int BIND_ATTEMPTS = 20;

    private final DatagramSocket udp_;
    private final ServerSocket tcp_;
    private final ScheduledExecutorService replies_;
    private final List<Query> queries_;
    private final List<String> serverNames_;
    private final AtomicInteger handshakes_;
    private volatile boolean closeAfterReply_;
    private volatile Function<Query, Reply> behavior_;
    private volatile boolean closed_;

    /**
     * A query as received.
     *
     * <p>{@code name}: its question's name, as sent (lower case, from Kona). {@code type}: its
     * record type. {@code id}: its ID. {@code tcp}: whether it came over TCP. {@code edns}: whether
     * it had an OPT record. {@code dnssecOk}: its DO bit. {@code raw}: the whole message.
     * {@code from}: where it came from.
     */
    public record Query(
            @Nullable String name,
            int type,
            int id,
            boolean tcp,
            boolean edns,
            boolean dnssecOk,
            byte[] raw,
            InetSocketAddress from) {

        public Query {
            checkNotNull(raw, "Raw cannot be null.");
            checkNotNull(from, "From cannot be null.");
        }

    }

    /**
     * What to answer: a message after {@code delayMillis}, or nothing; over TCP, {@code close}
     * closes the connection instead, without an answer.
     */
    public record Reply(
            @Nullable byte[] message,
            long delayMillis,
            boolean close) {

        public static Reply now(
                final byte[] message) {
            return new Reply(message, 0L, false);
        }

        public static Reply later(
                final byte[] message,
                final long delayMillis) {
            return new Reply(message, delayMillis, false);
        }

        public static Reply none() {
            return new Reply(null, 0L, false);
        }

        public static Reply closeConnection() {
            return new Reply(null, 0L, true);
        }

    }

    /**
     * A UDP socket and a TCP listener on the same port.
     *
     * <p>{@code udp}: the UDP socket. {@code tcp}: the TCP listener.
     */
    private record Sockets(
            DatagramSocket udp,
            ServerSocket tcp) {

        private Sockets {
            checkNotNull(udp, "UDP cannot be null.");
            checkNotNull(tcp, "TCP cannot be null.");
        }

    }

    public FakeUpstream() throws IOException {
        this(null);
    }

    /**
     * A fake upstream server on fresh ports.
     *
     * <p>{@code tls}: with a context, TCP speaks DNS over TLS; null for plain DNS.
     */
    public FakeUpstream(
            final SSLContext tls) throws IOException {
        replies_ = Executors.newScheduledThreadPool(2);
        queries_ = Lists.newCopyOnWriteArrayList();
        serverNames_ = Lists.newCopyOnWriteArrayList();
        handshakes_ = new AtomicInteger();
        behavior_ = q -> Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                        ImmutableList.of(FakeAnswers.ipv4(300, "192.0.2.1")), ImmutableList.of()));

        final Sockets sockets = bind(tls);
        udp_ = sockets.udp();
        tcp_ = sockets.tcp();
        start(this::serveUdp, "fake-upstream-udp");
        start(this::serveTcp, "fake-upstream-tcp");
    }

    /**
     * A TLS context serving the certificate in the PKCS12 test resource {@code keyStore}, whose
     * password is "foobar". Built from that file alone, never from the JVM's own key store.
     */
    public static SSLContext tls(
            final String keyStore) throws Exception {
        final KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = FakeUpstream.class.getResourceAsStream("/" + keyStore)) {
            keys.load(in, "foobar".toCharArray());
        }

        final KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, "foobar".toCharArray());
        final SSLContext context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), null, null);

        return context;
    }

    public String address() {
        return "127.0.0.1:" + udp_.getLocalPort();
    }

    /**
     * The name each TLS connection asked for (SNI), in order; "" for none.
     */
    public List<String> serverNames() {
        return ImmutableList.copyOf(serverNames_);
    }

    /**
     * TLS connections set up so far.
     */
    public int handshakes() {
        return handshakes_.get();
    }

    /**
     * Whether to close each TCP connection once it has answered.
     */
    public void setCloseAfterReply(
            final boolean closeAfterReply) {
        closeAfterReply_ = closeAfterReply;
    }

    public void setBehavior(
            final Function<Query, Reply> behavior) {
        behavior_ = behavior;
    }

    public List<Query> queries() {
        return ImmutableList.copyOf(queries_);
    }

    /**
     * Queries for {@code name} so far, over either transport.
     */
    public long count(
            final String name) {
        return queries_.stream().filter(q -> q.name().equals(name)).count();
    }

    /**
     * As {@link #count(String)}, but waits for at least {@code expected} first.
     */
    public long awaitCount(
            final String name,
            final long expected) throws InterruptedException {
        return awaitCount(q -> q.name().equals(name), expected);
    }

    /**
     * Queries matching {@code which}, once there are at least {@code expected} of them, or
     * {@link #AWAIT_MILLIS} has passed: as read at that moment, so a test can assert exactly
     * {@code expected}. This server reads each query on a thread of its own, so when Kona's answer
     * comes from another server first, this one may not have read its copy yet.
     */
    public long awaitCount(
            final Predicate<Query> which,
            final long expected) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(AWAIT_MILLIS);
        while (queries_.stream().filter(which).count() < expected && System.nanoTime() < deadline) {
            Thread.sleep(AWAIT_POLL_MILLIS);
        }

        return queries_.stream().filter(which).count();
    }

    public void clear() {
        queries_.clear();
        serverNames_.clear();
        handshakes_.set(0);
    }

    /**
     * Sends {@code message} to {@code to} from a different socket than the server's: a forgery.
     */
    public static void forge(
            final byte[] message,
            final InetSocketAddress to) throws IOException {
        try (DatagramSocket forger = TestDns.loopbackSocket()) {
            forger.send(new DatagramPacket(message, message.length, to));
        }
    }

    /**
     * Sends {@code message} to {@code to} from the server's own socket.
     */
    public void sendFromServer(
            final byte[] message,
            final InetSocketAddress to) throws IOException {
        udp_.send(new DatagramPacket(message, message.length, to));
    }

    @Override
    public void close() throws IOException {
        closed_ = true;
        replies_.shutdownNow();
        udp_.close();
        tcp_.close();
    }

    /**
     * A free UDP port, and a TCP listener on the same port number. The system picks the UDP port,
     * and the TCP port of that number may be taken by another socket: then both are closed and
     * another port tried, up to {@link #BIND_ATTEMPTS} times.
     */
    private static Sockets bind(
            final SSLContext tls) throws IOException {
        BindException taken = null;
        for (int attempt = 0; attempt < BIND_ATTEMPTS; attempt++) {
            final DatagramSocket udp = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            final ServerSocket tcp;
            try {
                tcp = tls == null ? new ServerSocket() : tls.getServerSocketFactory().createServerSocket();
            } catch (final IOException e) {
                udp.close();
                throw e;
            }

            try {
                tcp.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), udp.getLocalPort()));
                return new Sockets(udp, tcp);
            } catch (final BindException e) {
                tcp.close();
                udp.close();
                taken = e;
            } catch (final IOException e) {
                tcp.close();
                udp.close();
                throw e;
            }
        }

        throw taken;
    }

    private void serveUdp() {
        final byte[] buffer = new byte[65_535];
        while (!closed_) {
            try {
                final DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                udp_.receive(packet);
                final byte[] raw = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), 0, raw, 0, raw.length);
                final InetSocketAddress from = (InetSocketAddress) packet.getSocketAddress();
                final Query query = parse(raw, false, from);

                queries_.add(query);
                final Reply reply = behavior_.apply(query);
                if (reply.message() != null) {
                    replies_.schedule(() -> {
                        udp_.send(new DatagramPacket(reply.message(), reply.message().length, from));
                        return null;
                    }, reply.delayMillis(), TimeUnit.MILLISECONDS);
                }
            } catch (final IOException e) {
                if (!closed_) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    private void serveTcp() {
        while (!closed_) {
            try {
                final Socket socket = tcp_.accept();
                start(() -> serveConnection(socket), "fake-upstream-tcp-connection");
            } catch (final IOException e) {
                if (!closed_) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    private void serveConnection(
            final Socket socket) {
        try (socket) {
            if (socket instanceof SSLSocket tls) {
                tls.startHandshake();
                final List<SNIServerName> names = ((ExtendedSSLSession) tls.getSession()).getRequestedServerNames();
                serverNames_.add(names.isEmpty() ? "" : ((SNIHostName) names.get(0)).getAsciiName());
                handshakes_.incrementAndGet();
            }

            final DataInputStream in = new DataInputStream(socket.getInputStream());
            final DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            while (true) {
                final byte[] raw = new byte[in.readUnsignedShort()];
                in.readFully(raw);
                final Query query = parse(raw, true, (InetSocketAddress) socket.getRemoteSocketAddress());
                queries_.add(query);
                final Reply reply = behavior_.apply(query);

                if (reply.close()) {
                    return;
                }

                if (reply.message() != null) {
                    Thread.sleep(reply.delayMillis());
                    out.writeShort(reply.message().length);
                    out.write(reply.message());
                    out.flush();
                    if (closeAfterReply_) {
                        return;
                    }
                }
            }
        } catch (final IOException | InterruptedException e) {
            // The connection's done.
        }
    }

    private static Query parse(
            final byte[] raw,
            final boolean tcp,
            final InetSocketAddress from) {
        int position = 12;
        final StringBuilder name = new StringBuilder();
        while (raw[position] != 0) {
            final int length = raw[position];
            if (!name.isEmpty()) {
                name.append('.');
            }

            name.append(new String(raw, position + 1, length, StandardCharsets.US_ASCII));
            position += 1 + length;
        }

        position++;
        final int type = (raw[position] & 0xFF) << 8 | (raw[position + 1] & 0xFF);
        final boolean edns = ((raw[10] & 0xFF) << 8 | (raw[11] & 0xFF)) > 0;
        // The OPT record is last: its TTL's flags, whose top bit is DO, start 4 bytes from the end.
        final boolean dnssecOk = edns && (raw[raw.length - 4] & 0x80) != 0;

        return new Query(name.toString(), type, TestDns.id(raw), tcp, edns, dnssecOk, raw, from);
    }

    private static void start(
            final Runnable task,
            final String name) {
        final Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }

}
