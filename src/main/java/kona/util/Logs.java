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

/**
 * Helpers for logging values that arrive from the network.
 */
public final class Logs {

    private static final int MAX_LENGTH = 64;
    private static final char FIRST_PRINTABLE = 0x20;
    private static final char DELETE = 0x7F;

    private Logs() {
    }

    /**
     * A peer-supplied string made safe to log: control characters (newlines included, which could
     * forge log lines) become {@code ?}, and anything over 64 characters is truncated.
     */
    public static String safe(
            final String value) {
        if (value == null) {
            return "null";
        }

        final int length = Math.min(value.length(), MAX_LENGTH);
        final StringBuilder sb = new StringBuilder(length + 1);
        for (int i = 0; i < length; i++) {
            final char c = value.charAt(i);
            sb.append(c < FIRST_PRINTABLE || c == DELETE || Character.isISOControl(c) ? '?' : c);
        }

        if (value.length() > MAX_LENGTH) {
            sb.append('…');
        }

        return sb.toString();
    }

}
