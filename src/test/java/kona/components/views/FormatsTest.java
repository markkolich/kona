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

package kona.components.views;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class FormatsTest {

    @Test
    public void formatsForThePagesTest() {
        assertEquals("87,124", Formats.count(87_124L));
        assertEquals("0%", Formats.share(0L, 0L));
        assertEquals("33%", Formats.share(1L, 3L));
        assertEquals("<0.1%", Formats.percent(0.0001));
        assertEquals("85 µs", Formats.latency(85L));
        assertEquals("1.5 ms", Formats.latency(1_500L));
        assertEquals("23 ms", Formats.latency(23_400L));
        assertEquals("1h 02m", Formats.duration(Duration.ofMinutes(62)));
        assertEquals("192.0.2.53", Formats.server(new InetSocketAddress("192.0.2.53", 53)));
        assertEquals("127.0.0.1:5353", Formats.server(new InetSocketAddress("127.0.0.1", 5353)));
        assertEquals("2001:db8::1", Formats.server(new InetSocketAddress("2001:db8::1", 53)));
        assertEquals("[2001:db8::1]:5353", Formats.server(new InetSocketAddress("2001:db8::1", 5353)));
        assertEquals("192.0.2.53 over TLS (abc123.dns.example.com)",
                Formats.server(new InetSocketAddress("192.0.2.53", 853), "abc123.dns.example.com"));
        assertEquals("192.0.2.53:8853 over TLS (abc123.dns.example.com)",
                Formats.server(new InetSocketAddress("192.0.2.53", 8853), "abc123.dns.example.com"));
        assertEquals("192.0.2.53", Formats.server(new InetSocketAddress("192.0.2.53", 53), null));
    }

}
