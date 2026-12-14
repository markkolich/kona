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

package kona.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class LogsTest {

    /**
     * Identities arrive from the network before authentication: a newline in one must not be
     * able to start a forged log line.
     */
    @Test
    public void replacesControlCharactersTest() {
        assertEquals("alice?2026-11-26 INFO forged", Logs.safe("alice\n2026-11-26 INFO forged"));
        assertEquals("a?b?c", Logs.safe("a\rb\u0007c"));
        assertEquals("bob@example.com", Logs.safe("bob@example.com"));
        assertEquals("null", Logs.safe(null));
    }

    @Test
    public void truncatesLongValuesTest() {
        final String safe = Logs.safe("x".repeat(500));

        assertEquals(65, safe.length());
        assertEquals('…', safe.charAt(64));
    }

}
