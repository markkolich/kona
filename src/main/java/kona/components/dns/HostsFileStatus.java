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

import kona.engine.hosts.EtcHosts;

import javax.annotation.Nullable;
import java.time.Instant;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The hosts file as last read.
 *
 * <p>{@code hosts}: what it holds. {@code readAt}: when it was read. {@code millis}: how long
 * reading it took. {@code modified}: its modification time then, or null if it didn't exist.
 * {@code size}: its size then. {@code error}: why it couldn't be read, or null.
 */
public record HostsFileStatus(
        EtcHosts hosts,
        Instant readAt,
        long millis,
        @Nullable Instant modified,
        long size,
        @Nullable String error) {

    public HostsFileStatus {
        checkNotNull(hosts, "Hosts cannot be null.");
        checkNotNull(readAt, "Read at cannot be null.");
    }

}
