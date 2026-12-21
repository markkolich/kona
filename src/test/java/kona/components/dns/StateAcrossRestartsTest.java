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

package kona.components.dns;

import com.google.common.collect.ImmutableList;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import io.netty.handler.codec.dns.DnsResponse;
import kona.FakeAnswers;
import kona.FakeUpstream;
import kona.TestDns;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.state.StateFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kona stopped and started again on the same {@code kona.state.dir}, as a deploy does: the cache,
 * the last 24 hours, the clients and the query log come back, so an answer cached before the
 * restart is answered after it without asking upstream.
 */
public final class StateAcrossRestartsTest {

    @Test
    public void comesBackWithWhatItHadBeforeARestartTest(
            @TempDir final Path dir) throws Exception {
        final Path stateDir = dir.resolve("kona");
        try (FakeUpstream upstream = new FakeUpstream()) {
            upstream.setBehavior(q -> FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                    ImmutableList.of(FakeAnswers.ipv4(600, "192.0.2.80")), ImmutableList.of())));
            final KonaDnsConfig config = config(stateDir, upstream);

            final DnsServer before = new DnsServer(config);
            try {
                assertEquals(ImmutableList.of("192.0.2.80"), ask(before, 1, "foobar.example.com"));
                assertEquals(Outcome.FORWARDED, newest(before).outcome());
            } finally {
                before.destroy();
            }

            assertTrue(Files.isRegularFile(stateDir.resolve(StateFile.FILE_NAME)), "saved when it stopped");

            final DnsServer after = new DnsServer(config);
            try {
                // The question it forwarded before, answered from the cache it kept.
                assertEquals(ImmutableList.of("192.0.2.80"), ask(after, 2, "foobar.example.com"));
                assertEquals(1L, upstream.count("foobar.example.com"), "not asked again");
                final QueryLog.QueryEvent newest = newest(after);
                assertEquals(Outcome.CACHED, newest.outcome());
                assertEquals(2L, newest.seq(), "the query log's numbers carry on");
                // The charts and the client kept them too.
                final long upstreamToday = after.call(() -> after.getRate().day(NettyLoop.now()).upstream()
                        .stream()
                        .mapToLong(Long::longValue)
                        .sum());
                assertEquals(1L, upstreamToday);
                assertEquals(2L, after.call(() -> after.getClients().snapshot(NettyLoop.now(), "127.0.0.1")
                        .orElseThrow()
                        .queries()));
            } finally {
                after.destroy();
            }
        }
    }

    private static KonaDnsConfig config(
            final Path stateDir,
            final FakeUpstream upstream) {
        final String overrides = String.join("\n",
                "dns.bind = \"127.0.0.1:0\"",
                "hosts.file = \"src/test/resources/etc-hosts-test.txt\"",
                "upstream.servers = [\"" + upstream.address() + "\"]",
                "state.dir = \"" + stateDir + "\"",
                "state.save-interval = 1h");
        final Config config = ConfigFactory.parseString(overrides)
                .withFallback(ConfigFactory.parseResources("application.conf").getConfig("kona"))
                .resolve();

        return new KonaDnsConfig(config);
    }

    private static List<String> ask(
            final DnsServer dns,
            final int id,
            final String name) throws IOException {
        final int port = dns.getUdpAddress().getPort();
        final InetSocketAddress server = new InetSocketAddress("127.0.0.1", port);
        try (DatagramSocket socket = TestDns.loopbackSocket()) {
            socket.setSoTimeout(3_000);
            final byte[] query = TestDns.query(id, name, TestDns.A);
            socket.send(new DatagramPacket(query, query.length, server));
            final DatagramPacket packet = new DatagramPacket(new byte[4096], 4096);
            socket.receive(packet);

            final DnsResponse response = TestDns.decode(Arrays.copyOf(packet.getData(), packet.getLength()));
            try {
                return TestDns.answers(response);
            } finally {
                response.release();
            }
        }
    }

    private static QueryLog.QueryEvent newest(
            final DnsServer dns) throws Exception {
        final List<QueryLog.QueryEvent> events = dns.call(() -> dns.getLog().all());
        return events.get(events.size() - 1);
    }

}
