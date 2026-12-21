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
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.net.InetAddresses;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.RateMeter;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * How {@link Resolver} answers what it can't answer itself: from the cache; stale, when upstream
 * failed the question moments ago, or with the cache's serve-expired; and otherwise by asking
 * upstream, identical questions waiting on upstream sharing one query. A cached answer asked for
 * near the end of its life is refreshed ahead of time, with no client waiting.
 *
 * <p>Confined to the event loop.
 */
/* package */ final class UpstreamResolver {

    private static final int Z_AD_CD = 0x3;
    private static final int Z_CD = 0x1;

    private final Rules rules_;
    private final int maxPending_;
    private final Resolver.Upstream upstream_;
    private final ResponseCache cache_;
    private final RateMeter rate_;
    private final QueryRecorder recorder_;
    private final LongSupplier clock_;

    private final Map<ResponseCache.Key, List<Waiter>> pending_;

    private long blockedFromCache_;
    private long prefetched_;
    private long expiredRefreshed_;

    private record Waiter(
            Request request,
            Resolver.Reply reply) {

        private Waiter {
            checkNotNull(request, "Request cannot be null.");
            checkNotNull(reply, "Reply cannot be null.");
        }

    }

    /**
     * Asks {@code upstream}, with at most {@code maxPending} distinct questions waiting on it at
     * once, and caches its answers in {@code cache}; recording each query with {@code recorder}, at
     * the times {@code clock} gives.
     */
    /* package */ UpstreamResolver(
            final Rules rules,
            final int maxPending,
            final Resolver.Upstream upstream,
            final ResponseCache cache,
            final RateMeter rate,
            final QueryRecorder recorder,
            final LongSupplier clock) {
        pending_ = Maps.newHashMap();

        rules_ = rules;
        maxPending_ = maxPending;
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
        final ResponseCache.Key key = key(name, request);
        final Message cached = cache_.get(key, now);
        if (cached != null) {
            answerCached(name, cached, request, reply);
            if (!pending_.containsKey(key) && pending_.size() < maxPending_ / 2 && cache_.takePrefetch(key, now)) {
                prefetch(name, key);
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
            if (!pending_.containsKey(key) && pending_.size() < maxPending_) {
                askAhead(name, key);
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
     * it already is, or too many questions are waiting on upstream.
     */
    private void answerExpired(
            final String name,
            final ResponseCache.Key key,
            final Message expired,
            final Request request,
            final Resolver.Reply reply) {
        final boolean refreshing = pending_.containsKey(key);
        final boolean refresh = !refreshing && pending_.size() < maxPending_ / 2;
        answerStale(name, expired, request, reply, servedStale(refresh, refreshing));
        if (refresh) {
            expiredRefreshed_++;
            askAhead(name, key);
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
        final List<Waiter> waiting = pending_.get(key);
        if (waiting != null) {
            if (waiting.size() >= Resolver.MAX_WAITING) {
                reply.answer(Answer.of(Rcodes.SERVFAIL));
                recorder_.record(request, Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                        "too many queries waiting on the same question");
                return;
            }

            waiting.add(new Waiter(request, reply));
            return;
        }

        if (pending_.size() >= maxPending_) {
            reply.answer(Answer.of(Rcodes.SERVFAIL));
            recorder_.record(request, Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                    "too many questions waiting on upstream");
            return;
        }

        final List<Waiter> waiters = Lists.newArrayList(new Waiter(request, reply));
        pending_.put(key, waiters);
        upstream_.forward(name, request.type(), request.dnsClass(), request.recursionDesired(),
                request.z() & Z_AD_CD, upstreamEdns(key), callback(name, key, waiters));
    }

    /**
     * What becomes of a question asked of upstream, for the clients waiting on it (none, for a
     * prefetch, unless some arrived since its answer expired).
     */
    private Resolver.Upstream.Callback callback(
            final String name,
            final ResponseCache.Key key,
            final List<Waiter> waiters) {
        return new Resolver.Upstream.Callback() {
            @Override
            public void answered(
                    final Message response,
                    final InetSocketAddress server) {
                pending_.remove(key);
                final int rcode = response.rcode();
                if ((rcode == Rcodes.SERVFAIL || rcode == Rcodes.REFUSED) && cache_.hasStale(key, clock_.getAsLong())) {
                    upstreamFailed(name, key, "upstream answered " + Rcodes.name(rcode), waiters);
                    return;
                }

                upstreamAnswered(name, key, response, server, waiters);
            }

            @Override
            public void failed(
                    final String reason) {
                pending_.remove(key);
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
            final ResponseCache.Key key) {
        prefetched_++;
        askAhead(name, key);
    }

    /**
     * Asks upstream {@code key}'s question with no client waiting.
     */
    private void askAhead(
            final String name,
            final ResponseCache.Key key) {
        final List<Waiter> waiters = Lists.newArrayList();
        pending_.put(key, waiters);
        upstream_.forward(name, key.type(), key.dnsClass(), true, key.checkingDisabled() ? Z_CD : 0,
                upstreamEdns(key), callback(name, key, waiters));
    }

    /**
     * Upstream gave no answer in time, or SERVFAIL or REFUSED with an expired answer kept: each
     * client waiting gets that answer stale, or SERVFAIL without one.
     */
    private void upstreamFailed(
            final String name,
            final ResponseCache.Key key,
            final String reason,
            final List<Waiter> waiters) {
        final long now = clock_.getAsLong();
        cache_.failed(key, now);
        final Message stale = cache_.stale(key, now);
        for (final Waiter waiter : waiters) {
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

        reply.relay(forClient(cached, request));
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

        reply.relay(forClient(stale, request));
        recorder_.record(request, Outcome.STALE, Rcodes.name(stale.rcode()),
                stale.summaries(Resolver.MAX_LOGGED_ANSWERS), null, "expired answer: " + why);
    }

    private void upstreamAnswered(
            final String name,
            final ResponseCache.Key key,
            final Message response,
            final InetSocketAddress server,
            final List<Waiter> waiters) {
        final String upstream = InetAddresses.toAddrString(server.getAddress());
        final long now = clock_.getAsLong();
        waiters.forEach(waiter -> rate_.answered(now, false));
        // Cached as it came, even when it's dropped below: a cache hit drops it again (Dropped.of),
        // so a name upstream blocks is asked of upstream once per TTL, not every time.
        cache_.put(key, response, now);
        final Dropped dropped = Dropped.of(rules_, name, response);
        if (dropped != null) {
            for (final Waiter waiter : waiters) {
                waiter.reply().answer(Answer.of(Rcodes.NOERROR));
                recorder_.record(waiter.request(), dropped.outcome(), Rcodes.name(Rcodes.NOERROR),
                        ImmutableList.of(), upstream, dropped.why());
            }

            return;
        }

        final List<String> answers = response.summaries(Resolver.MAX_LOGGED_ANSWERS);
        for (final Waiter waiter : waiters) {
            waiter.reply().relay(forClient(response, waiter.request()));
            recorder_.record(waiter.request(), Outcome.FORWARDED, Rcodes.name(response.rcode()), answers, upstream,
                    null);
        }
    }

    /**
     * How the stale answer to an expired one is described in the query log.
     */
    private static String servedStale(
            final boolean refresh,
            final boolean refreshing) {
        if (refresh) {
            return "served stale, refreshing from upstream";
        } else if (refreshing) {
            return "served stale, already being refreshed";
        }

        return "served stale, not refreshed: too many questions waiting on upstream";
    }

    private static ResponseCache.Key key(
            final String name,
            final Request request) {
        return new ResponseCache.Key(name, request.type(), request.dnsClass(),
                request.edns() != null && request.edns().dnssecOk(), request.checkingDisabled());
    }

    /**
     * The EDNS a question is asked of upstream with: always some, whatever the client sent, so an
     * answer up to {@link Message#MAX_UDP_PAYLOAD} comes in one datagram and is cached once for
     * clients with EDNS and without; the DO bit as {@code key} has it.
     */
    private static Request.Edns upstreamEdns(
            final ResponseCache.Key key) {
        return new Request.Edns(Message.MAX_UDP_PAYLOAD, key.dnssecOk(), null);
    }

    /**
     * An upstream (or cached) answer for one client: its ID, its spelling of the name, Kona's own
     * OPT record if the client sent one (with its DO bit) and none if it didn't, and short enough
     * for it. Upstream's own OPT record goes, with its options (padding, a cookie, an extended
     * error). An answer whose OPT record can't be taken out ({@link Message#withoutOpt}: not the
     * last record, or an extended RCODE, which a question asked at EDNS version 0 without a cookie
     * never gets; and never cached) is relayed with it as it came, even to a client that sent none,
     * which RFC 6891 says not to do.
     */
    private static byte[] forClient(
            final Message response,
            final Request request) {
        final Message bare = response.withoutOpt();
        Message forClient = bare != null ? bare : response;
        if (bare != null && request.edns() != null) {
            final boolean dnssecOk = request.edns().dnssecOk();
            forClient = bare.withOpt(Message.MAX_UDP_PAYLOAD, dnssecOk);
        }

        return forClient.withId(request.id())
                .withQuestionName(request.name())
                .truncatedTo(request.maxResponseLength())
                .toBytes();
    }

}
