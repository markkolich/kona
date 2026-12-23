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

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import kona.engine.dns.cache.ResponseCache;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.util.List;
import java.util.Map;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The questions waiting on upstream, for {@link UpstreamResolver}: each with the queries waiting
 * on its answer, at most {@code max} of them at once, and at most {@code maxPerClient} asked by any
 * one client. A query that joins a question already asked doesn't count against its client; a
 * question asked with no client waiting (a refresh ahead of time) counts against the client whose
 * query set it off, if any.
 *
 * <p>Confined to the event loop.
 */
/* package */ final class PendingUpstream {

    private final int max_;
    private final int maxPerClient_;
    private final Map<ResponseCache.Key, List<Waiter>> waiting_;
    // Who asked each question (none for a refresh from the cache page), and how many each has waiting.
    private final Map<ResponseCache.Key, InetAddress> askedBy_;
    private final Map<InetAddress, Integer> byClient_;

    /**
     * A query waiting on a question's answer, and how to answer it.
     */
    /* package */ record Waiter(
            Request request,
            Resolver.Reply reply) {

        /* package */ Waiter {
            checkNotNull(request, "Request cannot be null.");
            checkNotNull(reply, "Reply cannot be null.");
        }

    }

    /* package */ PendingUpstream(
            final int max,
            final int maxPerClient) {
        waiting_ = Maps.newHashMap();
        askedBy_ = Maps.newHashMap();
        byClient_ = Maps.newHashMap();

        max_ = max;
        maxPerClient_ = maxPerClient;
    }

    /**
     * The queries waiting on {@code key}'s question, or null if it isn't waiting on upstream.
     */
    @Nullable
    /* package */ List<Waiter> get(
            final ResponseCache.Key key) {
        return waiting_.get(key);
    }

    /* package */ boolean contains(
            final ResponseCache.Key key) {
        return waiting_.containsKey(key);
    }

    /**
     * How many questions are waiting on upstream.
     */
    /* package */ int size() {
        return waiting_.size();
    }

    /**
     * Whether no more questions may be asked: {@code max} are waiting.
     */
    /* package */ boolean isFull() {
        return waiting_.size() >= max_;
    }

    /**
     * Whether there's room to ask a question no client is waiting on (a refresh ahead of time):
     * under half of {@code max} are waiting, so clients' questions always have the rest.
     */
    /* package */ boolean hasRoomAhead() {
        return waiting_.size() < max_ / 2;
    }

    /**
     * Whether {@code client} may ask no more: {@code maxPerClient} of the questions waiting are its.
     */
    /* package */ boolean isFullFor(
            final InetAddress client) {
        return byClient_.getOrDefault(client, 0) >= maxPerClient_;
    }

    /**
     * {@code key}'s question, asked by {@code client} for {@code waiter}: the queries waiting on it,
     * {@code waiter} first.
     */
    /* package */ List<Waiter> ask(
            final ResponseCache.Key key,
            final InetAddress client,
            final Waiter waiter) {
        final List<Waiter> waiters = Lists.newArrayList(waiter);
        waiting_.put(key, waiters);
        askedBy_.put(key, client);
        byClient_.merge(client, 1, Integer::sum);

        return waiters;
    }

    /**
     * {@code key}'s question, asked with no client waiting, counted against {@code client} unless
     * null: the queries waiting on it, none yet.
     */
    /* package */ List<Waiter> askAhead(
            final ResponseCache.Key key,
            @Nullable final InetAddress client) {
        final List<Waiter> waiters = Lists.newArrayList();
        waiting_.put(key, waiters);
        if (client != null) {
            askedBy_.put(key, client);
            byClient_.merge(client, 1, Integer::sum);
        }

        return waiters;
    }

    /**
     * {@code key}'s question, the one {@code waiters} wait on, is no longer waiting on upstream, nor
     * counted against whoever asked it: false, and nothing done, if it's done already, even if
     * {@code key} has been asked again since (that's another question, which waits on).
     */
    /* package */ boolean done(
            final ResponseCache.Key key,
            final List<Waiter> waiters) {
        if (waiting_.get(key) != waiters) {
            return false;
        }

        waiting_.remove(key);
        final InetAddress client = askedBy_.remove(key);
        if (client != null) {
            byClient_.computeIfPresent(client, (address, asked) -> asked > 1 ? asked - 1 : null);
        }

        return true;
    }

}
