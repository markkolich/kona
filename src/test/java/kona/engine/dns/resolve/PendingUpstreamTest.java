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

package kona.engine.dns.resolve;

import com.google.common.net.InetAddresses;
import kona.engine.dns.cache.ResponseCache;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class PendingUpstreamTest {

    private static final InetAddress CLIENT = InetAddresses.forString("192.168.77.50");
    private static final ResponseCache.Key KEY = new ResponseCache.Key("foobar.example.com", 1, 1, false, false);

    @Test
    public void leavesTheSameQuestionAskedAgainWaitingWhenTheFirstIsDoneTwiceTest() {
        final PendingUpstream pending = new PendingUpstream(8, 1);
        final List<PendingUpstream.Waiter> first = pending.ask(KEY, CLIENT, waiter());
        assertTrue(pending.isFullFor(CLIENT));
        assertTrue(pending.done(KEY, first));
        assertFalse(pending.isFullFor(CLIENT));

        // Asked again; then the first question's done again (a late callback, say): the second waits on.
        final List<PendingUpstream.Waiter> second = pending.ask(KEY, CLIENT, waiter());
        assertFalse(pending.done(KEY, first));
        assertTrue(pending.contains(KEY));
        assertTrue(pending.isFullFor(CLIENT));
        assertTrue(pending.done(KEY, second));
        assertFalse(pending.contains(KEY));
    }

    @Test
    public void countsARefreshAgainstTheClientWhoseQuerySetItOffTest() {
        final PendingUpstream pending = new PendingUpstream(8, 1);
        final List<PendingUpstream.Waiter> refresh = pending.askAhead(KEY, CLIENT);
        assertTrue(pending.isFullFor(CLIENT));
        pending.done(KEY, refresh);
        assertFalse(pending.isFullFor(CLIENT));

        pending.askAhead(KEY, null);
        assertFalse(pending.isFullFor(CLIENT), "a refresh from the cache page counts against no one");
    }

    private static PendingUpstream.Waiter waiter() {
        final Request request = new Request(new InetSocketAddress(CLIENT, 5353), Request.Transport.UDP, 1, 0, 1,
                "foobar.example.com", 1, 1, true, 0, null, System.nanoTime());
        return new PendingUpstream.Waiter(request, new Resolver.Reply() {
            @Override
            public void answer(
                    final Answer answer) {
            }

            @Override
            public void relay(
                    final byte[] message) {
            }
        });
    }

}
