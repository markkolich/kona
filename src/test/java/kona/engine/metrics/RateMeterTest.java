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

package kona.engine.metrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class RateMeterTest {

    @Test
    public void countsEachCompleteSecondBySeries() {
        final RateMeter meter = new RateMeter(10_000L);
        meter.add(10_100L, Outcome.HOSTS);
        meter.add(10_200L, Outcome.CACHED);
        meter.add(10_300L, Outcome.FORWARDED);
        meter.add(11_100L, Outcome.BLOCKED);
        meter.add(11_200L, Outcome.BLOCKED_UPSTREAM);
        final RateMeter.Live live = meter.live(12_000L);
        assertEquals(11L, live.second(), "the newest complete second");
        assertEquals(RateMeter.LIVE_SECONDS, live.here().size());
        final int last = RateMeter.LIVE_SECONDS - 1;
        assertEquals(2L, live.here().get(last - 1));
        assertEquals(1L, live.upstream().get(last - 1));
        assertEquals(2L, live.blocked().get(last));
        assertEquals(5L, meter.snapshot(12_000L).lastMinute());
        assertEquals(1.0, meter.snapshot(12_000L).perSecond());
    }

    @Test
    public void forgetsSecondsThatHavePassed() {
        final RateMeter meter = new RateMeter(0L);
        meter.add(100L, Outcome.FORWARDED);
        assertEquals(1L, meter.snapshot(1_000L).lastMinute());
        assertEquals(0L, meter.snapshot(62_000L).lastMinute());
        meter.add(500_000L, Outcome.FORWARDED);
        assertEquals(1L, meter.snapshot(501_000L).lastMinute(), "after a long quiet");
    }

}
