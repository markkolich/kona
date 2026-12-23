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

import com.google.common.collect.Maps;
import com.google.common.collect.Sets;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.util.Map;
import java.util.Set;

/**
 * The TCP listener's open connections, for {@link TcpFrontend}: how many there are, how many each
 * client has, and which to close to make room for another. That's the connection, of the client
 * with the most open, that has gone longest without a query: a client opening connection after
 * connection closes its own, not a slower one's kept open between queries. A forwarder trusted with
 * Client Subnet options isn't counted as a client, and has its connections closed only once no
 * one else's are left. Connections are whatever {@code C} the caller keeps them as.
 *
 * <p>Confined to the event loop.
 */
/* package */ final class TcpConnectionTable<C> {

    private final int max_;
    private final int maxPerClient_;
    // Each connection open, and its client, null for a forwarder's.
    private final Map<C, InetAddress> clients_;
    private final Map<InetAddress, Integer> byClient_;
    // The connections that may be closed to make room, the one longest without a query first.
    private final Set<C> byLastQuery_;

    private int open_;

    /* package */ TcpConnectionTable(
            final int max,
            final int maxPerClient) {
        clients_ = Maps.newHashMap();
        byClient_ = Maps.newHashMap();
        byLastQuery_ = Sets.newLinkedHashSet();

        max_ = max;
        maxPerClient_ = maxPerClient;
    }

    /* package */ int open() {
        return open_;
    }

    /* package */ boolean isFull() {
        return open_ >= max_;
    }

    /**
     * Whether {@code client} has as many connections open as it may: never for a forwarder.
     */
    /* package */ boolean isFullFor(
            final InetAddress client,
            final boolean forwarder) {
        return !forwarder && byClient_.getOrDefault(client, 0) >= maxPerClient_;
    }

    /**
     * {@code connection} is open, {@code client}'s (null for a forwarder's): it may be closed to make
     * room once every other has had a query since it opened.
     */
    /* package */ void opened(
            final C connection,
            @Nullable final InetAddress client) {
        open_++;
        clients_.put(connection, client);
        byLastQuery_.add(connection);
        if (client != null) {
            byClient_.merge(client, 1, Integer::sum);
        }
    }

    /**
     * A query on {@code connection}: the last to be closed to make room now, unless it's closing.
     */
    /* package */ void queried(
            final C connection) {
        if (byLastQuery_.remove(connection)) {
            byLastQuery_.add(connection);
        }
    }

    /**
     * {@code connection} is closed: counted no longer. Nothing if it wasn't counted.
     */
    /* package */ void closed(
            final C connection) {
        if (!clients_.containsKey(connection)) {
            return;
        }

        final InetAddress client = clients_.remove(connection);
        byLastQuery_.remove(connection);
        open_--;
        if (client != null) {
            byClient_.computeIfPresent(client, (address, open) -> open > 1 ? open - 1 : null);
        }
    }

    /**
     * The connection to close to make room for another, taken out of those that may be, or null if
     * none may: every one is closing already. It stays counted until {@link #closed}.
     */
    @Nullable
    /* package */ C toClose() {
        C chosen = null;
        int most = -1;
        for (final C connection : byLastQuery_) {
            final InetAddress client = clients_.get(connection);
            final int open = client == null ? 0 : byClient_.getOrDefault(client, 0);
            // The first of the most-connected client's, in the order they last had a query.
            if (open > most) {
                most = open;
                chosen = connection;
            }
        }

        if (chosen != null) {
            byLastQuery_.remove(chosen);
        }

        return chosen;
    }

}
