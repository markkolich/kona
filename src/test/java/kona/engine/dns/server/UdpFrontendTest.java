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

import com.google.common.collect.ImmutableList;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.socket.DatagramPacket;
import io.netty.handler.codec.dns.DnsResponse;
import kona.TestDns;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.resolve.Resolver;
import kona.engine.dns.resolve.Rules;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.net.Cidr;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

public final class UdpFrontendTest {

    private static final InetSocketAddress KONA = new InetSocketAddress("192.168.77.10", 53);
    private static final InetSocketAddress LAN_CLIENT = new InetSocketAddress("192.168.77.50", 5353);

    private Resolver resolver_;
    private EmbeddedChannel channel_;
    // The callback of the question that threw, called again too late.
    private Resolver.Upstream.Callback threw_;

    @BeforeEach
    public void setUp() {
        // An upstream that throws: a bug in answering a query, not a query that couldn't be read.
        resolver_ = new Resolver(new Rules(true, true, ImmutableList.of("home.foobar"), ImmutableList.of(), true,
                true, ImmutableList.of()), 7200L, 2, 2, ImmutableList.of(Cidr.parse("192.168.0.0/16")),
                ImmutableList.of(), (name, type, dnsClass, rd, z, edns, callback) -> {
                    threw_ = callback;
                    throw new IllegalStateException("foobar");
                }, new ResponseCache(100, 0L, 86_400L, false, 0L, 0L, 0L, 0L, false, false), new QueryLog(100),
                new RateMeter(0L), new ClientHistory(),
                EtcHosts.parse("test", "192.168.77.20 foobar.home.foobar foobar\n"));
        channel_ = new EmbeddedChannel();
        new UdpFrontend(resolver_).addTo(channel_.pipeline());
    }

    @AfterEach
    public void tearDown() {
        channel_.finishAndReleaseAll();
    }

    @Test
    public void countsWhatIsNotAQueryAsMalformedTest() {
        receive(new byte[] {1, 2, 3});
        assertEquals(1L, resolver_.counters().malformed());
        assertEquals(0L, resolver_.counters().failed());
    }

    @Test
    public void queryHittingABugIsNotMalformedAndTheListenerCarriesOnTest() {
        receive(TestDns.query(1, "foobar.example.com", TestDns.A));
        assertEquals(0L, resolver_.counters().malformed());
        assertEquals(1L, resolver_.counters().failed());
        assertEquals(0, resolver_.counters().pending(), "its question doesn't go on waiting on upstream");
        final DatagramPacket failed = channel_.readOutbound();
        assertNotNull(failed, "the query is answered");
        final DnsResponse servfail = TestDns.decode(ByteBufUtil.getBytes(failed.content()));
        try {
            assertEquals(1, servfail.id());
            assertEquals(TestDns.SERVFAIL, servfail.code().intValue());
        } finally {
            servfail.release();
            failed.release();
        }

        // Its timeout, say, once the throw has answered it: nothing more.
        threw_.failed("no answer from upstream in 3000 ms");
        channel_.runPendingTasks();
        assertNull(channel_.readOutbound(), "answered once");

        receive(TestDns.query(2, "foobar.home.foobar", TestDns.A));
        final DatagramPacket answer = channel_.readOutbound();
        assertNotNull(answer, "the next query is answered");
        final DnsResponse response = TestDns.decode(ByteBufUtil.getBytes(answer.content()));
        try {
            assertEquals(2, response.id());
            assertEquals(ImmutableList.of("192.168.77.20"), TestDns.answers(response));
        } finally {
            response.release();
            answer.release();
        }
    }

    private void receive(
            final byte[] datagram) {
        channel_.writeInbound(new DatagramPacket(Unpooled.wrappedBuffer(datagram), KONA, LAN_CLIENT));
        channel_.runPendingTasks();
    }

}
