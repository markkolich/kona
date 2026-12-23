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

import com.google.common.collect.ImmutableList;
import com.google.common.net.InetAddresses;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.RateMeter;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * How {@link Resolver} answers what it can't answer itself: from the cache; stale, when upstream
 * failed the question moments ago, or with the cache's serve-expired; and otherwise by asking
 * upstream, identical questions waiting on upstream sharing one query. A cached answer asked for
 * near the end of its life is refreshed ahead of time, with no client waiting.
 *
 * <p>Each client may have asked only so many of the questions waiting on upstream, so one asking
 * for names upstream is slow to answer can't take them all from everyone else; a refresh ahead of
 * time counts against the client whose query set it off.
 *
 * <p>An answer from upstream that can't be cached (a "not found" without an SOA, say, or one too big
 * to keep) still replaces what was cached for the question: the next client asks upstream, rather
 * than being served the old answer stale until it's kept no longer. An error (SERVFAIL, REFUSED,
 * FORMERR, NOTIMP, ...) says nothing of the name: with an expired answer kept, that's served stale
 * instead.
 *
 * <p>Confined to the event loop.
 */
/* package */ final class UpstreamResolver {

    private static final int Z_AD_CD = 0x3;
    private static final int Z_CD = 0x1;

    private final Rules rules_;
    private final Resolver.Upstream upstream_;
    private final ResponseCache cache_;
    private final RateMeter rate_;
    private final QueryRecorder recorder_;
    private final LongSupplier clock_;

    private final PendingUpstream pending_;

    private long blockedFromCache_;
    private long prefetched_;
    private long expiredRefreshed_;

    /**
     * Asks {@code upstream}, with at most {@code maxPending} distinct questions waiting on it at
     * once, {@code maxPendingPerClient} of them asked by any one client, and caches its answers in
     * {@code cache}; recording each query with {@code recorder}, at the times {@code clock} gives.
     */
    /* package */ UpstreamResolver(
            final Rules rules,
            final int maxPending,
            final int maxPendingPerClient,
            final Resolver.Upstream upstream,
            final ResponseCache cache,
            final RateMeter rate,
            final QueryRecorder recorder,
            final LongSupplier clock) {
        pending_ = new PendingUpstream(maxPending, maxPendingPerClient);

        rules_ = rules;
        upstream_ = upstream;
        cache_ = cache;
        rate_ = rate;
        recorder_ = recorder;
        clock_ = clock;
    }

    /**
     * Answers a query for {@code name} (normalized) that the hosts file and the rules don't.
     */
    /* package */ void resolve(
            final String name,
            final Request request,
            final Resolver.Reply reply) {
        final long now = clock_.getAsLong();
        final ResponseCache.Key key = UpstreamMessages.key(name, request);
        final Message cached = cache_.get(key, now);
        if (cached != null) {
            answerCached(name, cached, request, reply);
            final InetAddress client = recorder_.clientOf(request);
            if (!pending_.contains(key) && pending_.hasRoomAhead() && !pending_.isFullFor(client)
                    && cache_.takePrefetch(key, now)) {
                prefetch(name, key, client);
            }

            return;
        }

        // Upstream failed this question moments ago: its expired answer at once, rather than every
        // client waiting out the upstream timeout again.
        final Message stale = cache_.staleAfterFailure(key, now);
        if (stale != null) {
            answerStale(name, stale, request, reply, "upstream failed it in the last "
                    + TimeUnit.MILLISECONDS.toSeconds(ResponseCache.FAILURE_RECHECK_MILLIS) + " s");
            return;
        }

        // Expired, and served stale all the same (serve-expired), while it's asked of upstream
        // again behind it: once, however many clients ask meanwhile.
        final Message expired = cache_.expired(key, now);
        if (expired != null) {
            answerExpired(name, key, expired, request, reply);
            return;
        }

        askUpstream(name, key, request, reply);
    }

    /**
     * How a question not answered locally would be answered now, without asking anyone or counting
     * anything.
     */
    /* package */ Resolver.Preview preview(
            final String name,
            final int type) {
        final long now = clock_.getAsLong();
        final ResponseCache.Key key = new ResponseCache.Key(name, type, Resolver.CLASS_IN, false, false);
        final Message cached = cache_.peek(key, now);
        if (cached != null) {
            final Dropped dropped = Dropped.of(rules_, name, cached);
            if (dropped != null) {
                return new Resolver.Preview(dropped.outcome(), dropped.why() + " (cached)", ImmutableList.of());
            }

            return new Resolver.Preview(Outcome.CACHED, cached.minTtl().isPresent()
                    ? "for another " + cached.minTtl().getAsLong() + " s" : null,
                    cached.summaries(Resolver.MAX_LOGGED_ANSWERS));
        }

        if (!cache_.hasStale(key, now)) {
            return new Resolver.Preview(Outcome.FORWARDED, "not in the hosts file or the cache: asked of upstream",
                    ImmutableList.of());
        }

        final Message expired = cache_.expired(key, now);
        if (expired != null) {
            final Dropped dropped = Dropped.of(rules_, name, expired);
            return new Resolver.Preview(dropped != null ? dropped.outcome() : Outcome.STALE,
                    "expired: served stale, refreshing from upstream"
                            + (dropped != null ? " (" + dropped.why() + ")" : ""),
                    dropped != null ? ImmutableList.of() : expired.summaries(Resolver.MAX_LOGGED_ANSWERS));
        }

        return new Resolver.Preview(Outcome.FORWARDED, "expired: asked of upstream, served stale if that fails",
                ImmutableList.of());
    }

    /**
     * As {@link Resolver#refresh}.
     */
    /* package */ int refresh(
            final String name,
            final int type) {
        final List<ResponseCache.Key> keys = cache_.remove(name, type);
        for (final ResponseCache.Key key : keys) {
            if (!pending_.contains(key) && !pending_.isFull()) {
                askAhead(name, key, null);
            }
        }

        return keys.size();
    }

    /**
     * Questions waiting on upstream now.
     */
    /* package */ int pending() {
        return pending_.size();
    }

    /* package */ long blockedFromCache() {
        return blockedFromCache_;
    }

    /* package */ long prefetched() {
        return prefetched_;
    }

    /* package */ long expiredRefreshed() {
        return expiredRefreshed_;
    }

    /**
     * An expired answer, served stale (serve-expired) and asked of upstream again behind it, unless
     * it already is, or too many questions are waiting on upstream, or too many of the client's.
     */
    private void answerExpired(
            final String name,
            final ResponseCache.Key key,
            final Message expired,
            final Request request,
            final Resolver.Reply reply) {
        final boolean refreshing = pending_.contains(key);
        final InetAddress client = recorder_.clientOf(request);
        final boolean clientsFull = pending_.isFullFor(client);
        final boolean refresh = !refreshing && pending_.hasRoomAhead() && !clientsFull;
        answerStale(name, expired, request, reply, servedStale(refresh, refreshing, clientsFull));
        if (refresh) {
            expiredRefreshed_++;
            askAhead(name, key, client);
        }
    }

    /**
     * A query that has to wait on upstream: it joins the same question already asked, or asks it,
     * unless too many queries or questions are waiting already.
     */
    private void askUpstream(
            final String name,
            final ResponseCache.Key key,
            final Request request,
            final Resolver.Reply reply) {
        final List<PendingUpstream.Waiter> waiting = pending_.get(key);
        if (waiting != null) {
            if (waiting.size() >= Resolver.MAX_WAITING) {
                reply.answer(Answer.of(Rcodes.SERVFAIL));
                recorder_.record(request, Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                        "too many queries waiting on the same question");
                return;
            }

            waiting.add(new PendingUpstream.Waiter(request, reply));
            return;
        }

        if (pending_.isFull()) {
            reply.answer(Answer.of(Rcodes.SERVFAIL));
            recorder_.record(request, Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                    "too many questions waiting on upstream");
            return;
        }

        final InetAddress client = recorder_.clientOf(request);
        if (pending_.isFullFor(client)) {
            reply.answer(Answer.of(Rcodes.SERVFAIL));
            recorder_.record(request, Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                    "too many of this client's questions waiting on upstream");
            return;
        }

        final List<PendingUpstream.Waiter> waiters = pending_.ask(key, client,
                new PendingUpstream.Waiter(request, reply));
        forward(name, key, request.recursionDesired(), request.z() & Z_AD_CD, waiters);
    }

    /**
     * Asks upstream {@code key}'s question, now waiting on it. Should asking throw (a bug), the
     * question waits no longer, nor counts against whoever asked it, so its place isn't lost for
     * good; the queries waiting are answered as if upstream had failed it, and the bug goes on up.
     */
    private void forward(
            final String name,
            final ResponseCache.Key key,
            final boolean recursionDesired,
            final int z,
            final List<PendingUpstream.Waiter> waiters) {
        boolean asked = false;
        try {
            upstream_.forward(name, key.type(), key.dnsClass(), recursionDesired, z,
                    UpstreamMessages.upstreamEdns(key), callback(name, key, waiters));
            asked = true;
        } finally {
            // Unless it was answered, or failed, before it threw.
            if (!asked && pending_.done(key, waiters)) {
                upstreamFailed(name, key, "failed asking upstream", waiters);
            }
        }
    }

    /**
     * What becomes of a question asked of upstream, for the clients waiting on it (none, for a
     * prefetch, unless some arrived since its answer expired).
     */
    private Resolver.Upstream.Callback callback(
            final String name,
            final ResponseCache.Key key,
            final List<PendingUpstream.Waiter> waiters) {
        return new Resolver.Upstream.Callback() {
            @Override
            public void answered(
                    final Message response,
                    final InetSocketAddress server) {
                // Done already: asking upstream threw after this was set up, and forward answered them.
                if (!pending_.done(key, waiters)) {
                    return;
                }

                if (!UpstreamMessages.isAnswer(response) && cache_.hasStale(key, clock_.getAsLong())) {
                    upstreamFailed(name, key, "upstream answered " + Rcodes.name(response.rcode()), waiters);
                    return;
                }

                upstreamAnswered(name, key, response, server, waiters);
            }

            @Override
            public void failed(
                    final String reason) {
                if (!pending_.done(key, waiters)) {
                    return;
                }

                upstreamFailed(name, key, reason, waiters);
            }
        };
    }

    /**
     * Asks upstream again for an answer still cached, before it expires, with no client waiting: its
     * answer replaces the cached one. Clients asking meanwhile get the cached answer; any asking once
     * it has expired wait on this question, as on any other.
     */
    private void prefetch(
            final String name,
            final ResponseCache.Key key,
            final InetAddress client) {
        prefetched_++;
        askAhead(name, key, client);
    }

    /**
     * Asks upstream {@code key}'s question with no client waiting, counted against {@code client},
     * whose query set it off (none for a refresh from the cache page).
     */
    private void askAhead(
            final String name,
            final ResponseCache.Key key,
            @Nullable final InetAddress client) {
        final List<PendingUpstream.Waiter> waiters = pending_.askAhead(key, client);
        forward(name, key, true, key.checkingDisabled() ? Z_CD : 0, waiters);
    }

    /**
     * Upstream gave no answer in time, or an error (SERVFAIL, REFUSED, ...) with an expired answer kept: each
     * client waiting gets that answer stale, or SERVFAIL without one.
     */
    private void upstreamFailed(
            final String name,
            final ResponseCache.Key key,
            final String reason,
            final List<PendingUpstream.Waiter> waiters) {
        final long now = clock_.getAsLong();
        cache_.failed(key, now);
        final Message stale = cache_.stale(key, now);
        for (final PendingUpstream.Waiter waiter : waiters) {
            if (stale != null) {
                answerStale(name, stale, waiter.request(), waiter.reply(), reason);
            } else {
                rate_.answered(now, false);
                waiter.reply().answer(Answer.of(Rcodes.SERVFAIL));
                recorder_.record(waiter.request(), Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(),
                        null, reason);
            }
        }
    }

    private void answerCached(
            final String name,
            final Message cached,
            final Request request,
            final Resolver.Reply reply) {
        rate_.answered(clock_.getAsLong(), true);
        final Dropped dropped = Dropped.of(rules_, name, cached);
        if (dropped != null) {
            blockedFromCache_++;
            reply.answer(Answer.of(Rcodes.NOERROR));
            recorder_.record(request, dropped.outcome(), Rcodes.name(Rcodes.NOERROR), ImmutableList.of(), null,
                    dropped.why() + " (cached)");
            return;
        }

        reply.relay(UpstreamMessages.forClient(cached, request));
        recorder_.record(request, Outcome.CACHED, Rcodes.name(cached.rcode()),
                cached.summaries(Resolver.MAX_LOGGED_ANSWERS), null, null);
    }

    /**
     * An expired answer, served because upstream failed ({@code why}), dropped again if it was
     * when it came.
     */
    private void answerStale(
            final String name,
            final Message stale,
            final Request request,
            final Resolver.Reply reply,
            final String why) {
        rate_.answered(clock_.getAsLong(), true);
        final Dropped dropped = Dropped.of(rules_, name, stale);
        if (dropped != null) {
            blockedFromCache_++;
            reply.answer(Answer.of(Rcodes.NOERROR));
            recorder_.record(request, dropped.outcome(), Rcodes.name(Rcodes.NOERROR), ImmutableList.of(), null,
                    dropped.why() + " (expired answer: " + why + ")");
            return;
        }

        reply.relay(UpstreamMessages.forClient(stale, request));
        recorder_.record(request, Outcome.STALE, Rcodes.name(stale.rcode()),
                stale.summaries(Resolver.MAX_LOGGED_ANSWERS), null, "expired answer: " + why);
    }

    private void upstreamAnswered(
            final String name,
            final ResponseCache.Key key,
            final Message response,
            final InetSocketAddress server,
            final List<PendingUpstream.Waiter> waiters) {
        final String upstream = InetAddresses.toAddrString(server.getAddress());
        final long now = clock_.getAsLong();
        waiters.forEach(waiter -> rate_.answered(now, false));

        // Cached as it came, even when it's dropped below: a cache hit drops it again (Dropped.of),
        // so a name upstream blocks is asked of upstream once per TTL, not every time.
        if (!cache_.put(key, response, now) && UpstreamMessages.isAnswer(response)) {
            // Upstream's answer now, which can't be kept (no SOA to say for how long, too big, ...):
            // what was cached before mustn't stand in for it, served stale or until it expires. An
            // error, which says nothing of the name, leaves it be.
            cache_.forget(key);
        }

        final Dropped dropped = Dropped.of(rules_, name, response);
        if (dropped != null) {
            for (final PendingUpstream.Waiter waiter : waiters) {
                waiter.reply().answer(Answer.of(Rcodes.NOERROR));
                recorder_.record(waiter.request(), dropped.outcome(), Rcodes.name(Rcodes.NOERROR),
                        ImmutableList.of(), upstream, dropped.why());
            }

            return;
        }

        final List<String> answers = response.summaries(Resolver.MAX_LOGGED_ANSWERS);
        for (final PendingUpstream.Waiter waiter : waiters) {
            waiter.reply().relay(UpstreamMessages.forClient(response, waiter.request()));
            recorder_.record(waiter.request(), Outcome.FORWARDED, Rcodes.name(response.rcode()), answers, upstream,
                    null);
        }
    }

    /**
     * How the stale answer to an expired one is described in the query log.
     */
    private static String servedStale(
            final boolean refresh,
            final boolean refreshing,
            final boolean clientsFull) {
        if (refresh) {
            return "served stale, refreshing from upstream";
        } else if (refreshing) {
            return "served stale, already being refreshed";
        } else if (clientsFull) {
            return "served stale, not refreshed: too many of this client's questions waiting on upstream";
        }

        return "served stale, not refreshed: too many questions waiting on upstream";
    }

}
