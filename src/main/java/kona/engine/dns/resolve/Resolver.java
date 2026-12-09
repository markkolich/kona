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

package kona.engine.dns.resolve;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.net.InetAddresses;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.Message;
import kona.engine.dns.Names;
import kona.engine.dns.Rcodes;
import kona.engine.dns.RecordTypes;
import kona.engine.hosts.EtcHosts;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.net.Cidr;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * Answers queries the way dnsmasq did on the Pi: from the hosts file first; then, for names that
 * mustn't leave the house (a local domain, a plain name, a reverse lookup of a private address),
 * "not found"; then from the cache; and otherwise by asking every upstream server at once and
 * relaying the first good answer, unless it points a public name at a private address (DNS
 * rebinding), which is passed on as no records. Identical questions waiting on upstream share
 * one query.
 *
 * <p>When upstream fails a question (no answer in time, or SERVFAIL or REFUSED) whose answer has
 * expired from the cache but is still kept, that answer is served stale instead (RFC 8767), and
 * for a while after, at once. With the cache's serve-expired, an expired answer still kept is
 * served at once whenever it's asked for, and refreshed from upstream behind it. A cached answer
 * asked for near the end of its life is refreshed from upstream ahead of time, with no client
 * waiting.
 *
 * <p>Upstream is always asked with EDNS, whether the client used it or not, and each answer is
 * cached once for both: a client that sent an OPT record gets Kona's own in the answer, one that
 * didn't gets none.
 *
 * <p>Every query is recorded in the {@link QueryLog} and the {@link RateMeter}, for the pages.
 *
 * <p>Confined to the event loop, as are its cache, its log and its meter.
 */
public final class Resolver {

    private static final Logger LOG = LoggerFactory.getLogger(Resolver.class);

    private static final int CLASS_IN = 1;
    private static final int Z_AD_CD = 0x3;
    private static final int Z_CD = 0x1;
    private static final int MAX_LOGGED_ANSWERS = 8;

    /**
     * How many queries may wait on one question already asked of upstream. Each is answered when
     * upstream answers, so without a limit a client repeating a slow question could pile up
     * queries in memory, and answers toward whatever source addresses they claimed.
     */
    /* package */ static final int MAX_WAITING = 64;

    /**
     * The most often a query that hit a bug is logged: whoever found it could otherwise repeat it
     * to flood the log.
     */
    private static final long FAILURE_LOG_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(1L);

    private final Rules rules_;
    private final long hostsTtlSeconds_;
    private final int maxPending_;
    private final List<Cidr> allowed_;
    private final List<Cidr> clientSubnetFrom_;
    private final Upstream upstream_;
    private final ResponseCache cache_;
    private final QueryLog log_;
    private final RateMeter rate_;
    private final ClientHistory clients_;

    private final Map<ResponseCache.Key, List<Waiter>> pending_ = Maps.newHashMap();
    private final long[] outcomes_ = new long[Outcome.values().length];

    private EtcHosts hosts_;
    private LongSupplier clock_ = NettyLoop::now;
    private long udp_;
    private long tcp_;
    private long malformed_;
    private long failed_;
    private long blockedFromCache_;
    private long prefetched_;
    private long expiredRefreshed_;
    // When a query that hit a bug was last logged (NettyLoop.now()), and how many have since.
    private long failureLoggedAt_ = Long.MIN_VALUE;
    private long failuresSinceLogged_;

    /**
     * How an answer gets back to the client: the front end the query came in on implements it.
     */
    public interface Reply {

        /**
         * Sends an answer Kona made itself.
         */
        void answer(
                Answer answer);

        /**
         * Sends an upstream answer, as is: its ID and question already the client's, and short
         * enough for it.
         */
        void relay(
                byte[] message);

    }

    /**
     * Where questions Kona can't answer itself go: every upstream server.
     */
    public interface Upstream {

        /**
         * What becomes of a question sent upstream. Called on the event loop, exactly once.
         */
        interface Callback {

            void answered(
                    Message response,
                    InetSocketAddress server);

            void failed(
                    String reason);

        }

        void forward(
                String name,
                int type,
                int dnsClass,
                boolean recursionDesired,
                int z,
                Request.Edns edns,
                Callback callback);

    }

    /**
     * What the hosts file or the rules answer, without asking upstream.
     *
     * @param outcome {@link Outcome#HOSTS}, {@link Outcome#BLOCKED} or {@link Outcome#LOCAL}
     * @param answer the answer
     * @param detail why, for the query log, or null
     */
    public record Local(
            Outcome outcome,
            Answer answer,
            String detail) {

    }

    /**
     * What a question would get now, for the lookup page: how it would be answered, and with what.
     *
     * @param outcome how
     * @param detail why, or null
     * @param answers the answer's records, briefly (empty for one that has to go upstream)
     */
    public record Preview(
            Outcome outcome,
            String detail,
            List<String> answers) {

    }

    /**
     * Counts since startup.
     *
     * @param udp queries over UDP
     * @param tcp queries over TCP
     * @param outcomes queries by how they were answered, in {@link Outcome}'s order
     * @param malformed messages that couldn't be read as a query
     * @param failed queries that couldn't be answered because of a bug ({@link #failed})
     * @param pending questions waiting on upstream now
     * @param blockedFromCache queries blocked upstream (or dropped as rebinding) answered from the
     *     cache: counted in {@code outcomes} as blocked upstream, but answered here
     * @param prefetched cached answers refreshed from upstream ahead of their expiry
     * @param expiredRefreshed expired answers served at once and refreshed from upstream behind
     *     them (the cache's serve-expired)
     */
    public record Counters(
            long udp,
            long tcp,
            List<Long> outcomes,
            long malformed,
            long failed,
            int pending,
            long blockedFromCache,
            long prefetched,
            long expiredRefreshed) {

        public long queries() {
            return udp + tcp;
        }

        public long count(
                final Outcome outcome) {
            return outcomes.get(outcome.ordinal());
        }

    }

    private record Dropped(
            Outcome outcome,
            String why) {

    }

    private record Waiter(
            Request request,
            Reply reply) {

    }

    /**
     * A resolver with the hosts file it starts with.
     *
     * @param rules what's answered here, and what isn't passed on
     * @param hostsTtlSeconds the TTL of answers from the hosts file (dnsmasq's local-ttl)
     * @param maxPending the most distinct questions waiting on upstream at once
     * @param allowed the networks queries are answered for
     * @param clientSubnetFrom the forwarders whose queries are counted as from the address in their
     *     Client Subnet option (RFC 7871), e.g. a VPN server that sends every device's DNS from
     *     its own address
     */
    public Resolver(
            final Rules rules,
            final long hostsTtlSeconds,
            final int maxPending,
            final List<Cidr> allowed,
            final List<Cidr> clientSubnetFrom,
            final Upstream upstream,
            final ResponseCache cache,
            final QueryLog log,
            final RateMeter rate,
            final ClientHistory clients,
            final EtcHosts hosts) {
        rules_ = rules;
        hostsTtlSeconds_ = hostsTtlSeconds;
        maxPending_ = maxPending;
        allowed_ = ImmutableList.copyOf(allowed);
        clientSubnetFrom_ = ImmutableList.copyOf(clientSubnetFrom);
        upstream_ = upstream;
        cache_ = cache;
        log_ = log;
        rate_ = rate;
        clients_ = clients;
        hosts_ = hosts;
    }

    public void setHosts(
            final EtcHosts hosts) {
        hosts_ = hosts;
    }

    public EtcHosts getHosts() {
        return hosts_;
    }

    /**
     * The clock answers are aged by, {@link NettyLoop#now} but in tests.
     */
    /* package */ void setClock(
            final LongSupplier clock) {
        clock_ = clock;
    }

    /**
     * Whether queries from {@code address} are answered.
     */
    public boolean isAllowed(
            final InetAddress address) {
        return allowed_.stream().anyMatch(cidr -> cidr.contains(address));
    }

    /**
     * Who a query is from, for the query log and the clients' history: the address in its Client
     * Subnet option when it comes from a forwarder Kona trusts with one, else where it came from.
     * Only these records change: answers go to where the query came from, and the allow list is
     * checked against that too.
     */
    public InetAddress clientOf(
            final Request request) {
        final InetAddress source = request.client().getAddress();
        final Request.Edns edns = request.edns();
        if (edns != null && edns.clientSubnet() != null
                && clientSubnetFrom_.stream().anyMatch(cidr -> cidr.contains(source))) {
            return edns.clientSubnet();
        }
        return source;
    }

    /**
     * A message that couldn't be read as a query: counted, never answered.
     */
    public void malformed() {
        malformed_++;
    }

    /**
     * A query that couldn't be answered because of a bug, not because it was malformed: counted,
     * and logged with its stack trace at most once a minute, with how many more there were since.
     */
    public void failed(
            final Request.Transport transport,
            final Throwable cause) {
        failed_++;
        final long now = clock_.getAsLong();
        if (failureLoggedAt_ != Long.MIN_VALUE && now - failureLoggedAt_ < FAILURE_LOG_INTERVAL_MILLIS) {
            failuresSinceLogged_++;
            return;
        }
        if (failuresSinceLogged_ > 0L) {
            LOG.warn("Failed to answer a {} query ({} more since the last one logged)", transport,
                    failuresSinceLogged_, cause);
        } else {
            LOG.warn("Failed to answer a {} query", transport, cause);
        }
        failureLoggedAt_ = now;
        failuresSinceLogged_ = 0L;
    }

    public void resolve(
            final Request request,
            final Reply reply) {
        if (request.transport() == Request.Transport.TCP) {
            tcp_++;
        } else {
            udp_++;
        }
        if (!isAllowed(request.client().getAddress())) {
            // Not answered at all, as dnsmasq ignores queries from other networks: no reflection.
            record(request, Outcome.REFUSED, "", ImmutableList.of(), null, "not from an allowed network");
            return;
        }
        if (request.opcode() != 0) {
            refuse(request, reply, Rcodes.NOTIMP, "opcode " + request.opcode() + " isn't supported");
            return;
        }
        if (request.questions() != 1) {
            refuse(request, reply, Rcodes.FORMERR, request.questions() + " questions, not one");
            return;
        }
        final String name = Names.normalize(request.name());
        if (!Names.isValid(name)) {
            refuse(request, reply, Rcodes.FORMERR, "not a valid name");
            return;
        }
        if (request.dnsClass() != CLASS_IN) {
            refuse(request, reply, Rcodes.REFUSED, "class " + request.dnsClass() + " isn't served");
            return;
        }
        if (request.type() == RecordTypes.AXFR || request.type() == RecordTypes.IXFR) {
            refuse(request, reply, Rcodes.REFUSED, "zone transfers aren't served");
            return;
        }

        final Optional<Local> local = local(name, request.type());
        if (local.isPresent()) {
            reply.answer(local.get().answer());
            record(request, local.get().outcome(), Rcodes.name(local.get().answer().rcode()),
                    summaries(local.get().answer()), null, local.get().detail());
            return;
        }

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
        // Expired, and served at once all the same (serve-expired), while it's asked of upstream
        // again behind it: once, however many clients ask meanwhile.
        final Message expired = cache_.expired(key, now);
        if (expired != null) {
            final boolean refreshing = pending_.containsKey(key);
            final boolean refresh = !refreshing && pending_.size() < maxPending_ / 2;
            final String why = refresh ? "served at once, refreshing from upstream"
                    : refreshing ? "served at once, already being refreshed"
                    : "served at once, not refreshed: too many questions waiting on upstream";
            answerStale(name, expired, request, reply, why);
            if (refresh) {
                expiredRefreshed_++;
                askAhead(name, key);
            }
            return;
        }

        final List<Waiter> waiting = pending_.get(key);
        if (waiting != null) {
            if (waiting.size() >= MAX_WAITING) {
                reply.answer(Answer.of(Rcodes.SERVFAIL));
                record(request, Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                        "too many queries waiting on the same question");
                return;
            }
            waiting.add(new Waiter(request, reply));
            return;
        }
        if (pending_.size() >= maxPending_) {
            reply.answer(Answer.of(Rcodes.SERVFAIL));
            record(request, Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                    "too many questions waiting on upstream");
            return;
        }
        final List<Waiter> waiters = Lists.newArrayList(new Waiter(request, reply));
        pending_.put(key, waiters);
        upstream_.forward(name, request.type(), request.dnsClass(), request.recursionDesired(),
                request.z() & Z_AD_CD, upstreamEdns(key), callback(name, key, waiters));
    }

    /**
     * What the hosts file and the rules answer for a question, if they do.
     */
    public Optional<Local> local(
            final String name,
            final int type) {
        final Optional<EtcHosts.Entry> entry = hosts_.lookup(name);
        if (entry.isPresent()) {
            return Optional.of(fromHosts(entry.get(), type));
        }
        final Optional<String> host = Names.reverseAddress(name).flatMap(hosts_::nameOf);
        if (host.isPresent()) {
            if (type == RecordTypes.PTR || type == RecordTypes.ANY) {
                return Optional.of(new Local(Outcome.HOSTS, new Answer(Rcodes.NOERROR, true,
                        ImmutableList.of(new Answer.Record(RecordTypes.PTR, hostsTtlSeconds_, null, host.get()))),
                        null));
            }
            return Optional.of(new Local(Outcome.HOSTS, new Answer(Rcodes.NOERROR, true, ImmutableList.of()),
                    "no " + RecordTypes.name(type) + " record in the hosts file"));
        }
        final Optional<Names.ReverseNetwork> network = Names.reverseNetwork(name);
        if (rules_.bogusPriv() && network.isPresent() && Rules.isPrivate(network.get().network())) {
            // A network the hosts file has addresses in exists, with nothing of its own: "not
            // found" would tell a client that caches it (RFC 8020) that its addresses don't exist.
            if (!network.get().below() && hosts_.hasAddressIn(network.get().network())) {
                return Optional.of(new Local(Outcome.LOCAL, new Answer(Rcodes.NOERROR, true, ImmutableList.of()),
                        "a private network with addresses in the hosts file"));
            }
            return Optional.of(notFound(Names.reverseAddress(name).isPresent()
                    ? "a private address, not in the hosts file"
                    : "under a private network's reverse name, never sent upstream"));
        }
        final String domain = rules_.localDomainOf(name);
        if (domain != null) {
            return Optional.of(notFound("in " + domain + ", which is only answered from the hosts file"));
        }
        if (rules_.domainNeeded() && Names.isPlain(name)) {
            return Optional.of(notFound("a plain name, never sent upstream"));
        }
        return Optional.empty();
    }

    /**
     * How a question would be answered now, without asking anyone or counting anything.
     */
    public Preview preview(
            final String name,
            final int type) {
        final Optional<Local> local = local(name, type);
        if (local.isPresent()) {
            return new Preview(local.get().outcome(), local.get().detail(), summaries(local.get().answer()));
        }
        final long now = clock_.getAsLong();
        final ResponseCache.Key key = new ResponseCache.Key(name, type, CLASS_IN, false, false);
        final Message cached = cache_.peek(key, now);
        if (cached != null) {
            final Dropped dropped = dropped(rules_, name, cached);
            if (dropped != null) {
                return new Preview(dropped.outcome(), dropped.why() + " (cached)", ImmutableList.of());
            }
            return new Preview(Outcome.CACHED, cached.minTtl().isPresent()
                    ? "for another " + cached.minTtl().getAsLong() + " s" : null,
                    cached.summaries(MAX_LOGGED_ANSWERS));
        }
        if (!cache_.hasStale(key, now)) {
            return new Preview(Outcome.FORWARDED, "not in the hosts file or the cache: asked of upstream",
                    ImmutableList.of());
        }
        final Message expired = cache_.expired(key, now);
        if (expired != null) {
            final Dropped dropped = dropped(rules_, name, expired);
            return new Preview(dropped != null ? dropped.outcome() : Outcome.STALE,
                    "expired: served at once, and asked of upstream again behind it"
                            + (dropped != null ? " (" + dropped.why() + ")" : ""),
                    dropped != null ? ImmutableList.of() : expired.summaries(MAX_LOGGED_ANSWERS));
        }
        return new Preview(Outcome.FORWARDED, "expired from the cache: asked of upstream, the expired answer "
                + "served if that fails", ImmutableList.of());
    }

    public Counters counters() {
        return new Counters(udp_, tcp_, Arrays.stream(outcomes_).boxed().collect(ImmutableList.toImmutableList()),
                malformed_, failed_, pending_.size(), blockedFromCache_, prefetched_, expiredRefreshed_);
    }

    /**
     * What becomes of a question asked of upstream, for the clients waiting on it (none, for a
     * prefetch, unless some arrived since its answer expired).
     */
    private Upstream.Callback callback(
            final String name,
            final ResponseCache.Key key,
            final List<Waiter> waiters) {
        return new Upstream.Callback() {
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
     * Forgets the cached answers to {@code name}'s {@code type} records, whatever else they were
     * cached under (DO, CD), and asks upstream for each again now, with no client waiting, as
     * a prefetch does: clients asking meanwhile wait on that question, and its answer is cached as
     * any other. What the cache page's refresh does, after a name is allowed upstream, say. One
     * already being asked isn't asked twice; with {@code max-pending} questions waiting on upstream,
     * the rest are only forgotten, and the next client to ask asks.
     *
     * @return how many cached answers were forgotten; 0 if there were none
     */
    public int refresh(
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
                record(waiter.request(), Outcome.FAILED, Rcodes.name(Rcodes.SERVFAIL), ImmutableList.of(), null,
                        reason);
            }
        }
    }

    private void answerCached(
            final String name,
            final Message cached,
            final Request request,
            final Reply reply) {
        rate_.answered(clock_.getAsLong(), true);
        final Dropped dropped = dropped(rules_, name, cached);
        if (dropped != null) {
            blockedFromCache_++;
            reply.answer(Answer.of(Rcodes.NOERROR));
            record(request, dropped.outcome(), Rcodes.name(Rcodes.NOERROR), ImmutableList.of(), null,
                    dropped.why() + " (cached)");
            return;
        }
        reply.relay(forClient(cached, request));
        record(request, Outcome.CACHED, Rcodes.name(cached.rcode()), cached.summaries(MAX_LOGGED_ANSWERS), null, null);
    }

    /**
     * An expired answer, served because upstream failed ({@code why}), dropped again if it was
     * when it came.
     */
    private void answerStale(
            final String name,
            final Message stale,
            final Request request,
            final Reply reply,
            final String why) {
        rate_.answered(clock_.getAsLong(), true);
        final Dropped dropped = dropped(rules_, name, stale);
        if (dropped != null) {
            blockedFromCache_++;
            reply.answer(Answer.of(Rcodes.NOERROR));
            record(request, dropped.outcome(), Rcodes.name(Rcodes.NOERROR), ImmutableList.of(), null,
                    dropped.why() + " (expired answer: " + why + ")");
            return;
        }
        reply.relay(forClient(stale, request));
        record(request, Outcome.STALE, Rcodes.name(stale.rcode()), stale.summaries(MAX_LOGGED_ANSWERS), null,
                "expired answer: " + why);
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
        // Cached as it came, even when it's dropped below: a cache hit drops it again (dropped(...)),
        // so a name upstream blocks is asked of upstream once per TTL, not every time.
        cache_.put(key, response, now);
        final Dropped dropped = dropped(rules_, name, response);
        if (dropped != null) {
            for (final Waiter waiter : waiters) {
                waiter.reply().answer(Answer.of(Rcodes.NOERROR));
                record(waiter.request(), dropped.outcome(), Rcodes.name(Rcodes.NOERROR), ImmutableList.of(),
                        upstream, dropped.why());
            }
            return;
        }
        final List<String> answers = response.summaries(MAX_LOGGED_ANSWERS);
        for (final Waiter waiter : waiters) {
            waiter.reply().relay(forClient(response, waiter.request()));
            record(waiter.request(), Outcome.FORWARDED, Rcodes.name(response.rcode()), answers, upstream, null);
        }
    }

    /**
     * How an upstream answer for {@code name} is dropped when it's served, from upstream or the
     * cache: {@link Outcome#BLOCKED_UPSTREAM} or {@link Outcome#REBIND}, or empty if it's passed
     * on. What the cache page shows of each answer it holds.
     */
    public static Optional<Outcome> droppedAs(
            final Rules rules,
            final String name,
            final Message response) {
        return Optional.ofNullable(dropped(rules, name, response)).map(Dropped::outcome);
    }

    /**
     * Why an upstream answer is dropped, if it is: as dnsmasq's stop-dns-rebind, an answer pointing
     * {@code name} at a private address loses its records, leaving NOERROR and none. All of them
     * 0.0.0.0 or :: is how NextDNS and the like block a name: blocked upstream.
     */
    private static Dropped dropped(
            final Rules rules,
            final String name,
            final Message response) {
        final List<InetAddress> rebinding = response.addresses().stream()
                .filter(address -> rules.isRebind(name, address))
                .collect(ImmutableList.toImmutableList());
        if (rebinding.isEmpty()) {
            return null;
        }
        final boolean blocked = rebinding.stream().allMatch(InetAddress::isAnyLocalAddress);
        final String addresses = rebinding.stream().map(InetAddresses::toAddrString).distinct()
                .collect(Collectors.joining(", "));
        return new Dropped(blocked ? Outcome.BLOCKED_UPSTREAM : Outcome.REBIND,
                "upstream answered " + addresses + (blocked ? "" : ", a private address: dropped"));
    }

    private Local fromHosts(
            final EtcHosts.Entry entry,
            final int type) {
        final List<InetAddress> addresses = switch (type) {
            case RecordTypes.A -> entry.ipv4();
            case RecordTypes.AAAA -> entry.ipv6();
            case RecordTypes.ANY -> entry.addresses();
            default -> ImmutableList.of();
        };
        final List<Answer.Record> records = addresses.stream()
                .map(this::hostsRecord)
                .collect(ImmutableList.toImmutableList());
        final Answer answer = new Answer(Rcodes.NOERROR, true, records);
        final String none = records.isEmpty() ? "no " + RecordTypes.name(type) + " record in the hosts file" : null;
        if (entry.isBlocked()) {
            return new Local(Outcome.BLOCKED, answer, none != null ? none : "in the hosts file as "
                    + InetAddresses.toAddrString(entry.addresses().get(0)));
        }
        return new Local(Outcome.HOSTS, answer, none);
    }

    private Answer.Record hostsRecord(
            final InetAddress address) {
        final int type = address instanceof Inet4Address ? RecordTypes.A : RecordTypes.AAAA;
        return new Answer.Record(type, hostsTtlSeconds_, address, null);
    }

    private static Local notFound(
            final String why) {
        return new Local(Outcome.LOCAL, new Answer(Rcodes.NXDOMAIN, true, ImmutableList.of()), why);
    }

    private void refuse(
            final Request request,
            final Reply reply,
            final int rcode,
            final String why) {
        reply.answer(Answer.of(rcode));
        record(request, Outcome.REFUSED, Rcodes.name(rcode), ImmutableList.of(), null, why);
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
            forClient = bare.withOpt(Message.MAX_UDP_PAYLOAD, request.edns().dnssecOk());
        }
        return forClient.withId(request.id())
                .withQuestionName(request.name())
                .truncatedTo(request.maxResponseLength())
                .toBytes();
    }

    private static List<String> summaries(
            final Answer answer) {
        return answer.records().stream()
                .map(r -> r.address() != null ? InetAddresses.toAddrString(r.address()) : "PTR " + r.target())
                .collect(ImmutableList.toImmutableList());
    }

    private void record(
            final Request request,
            final Outcome outcome,
            final String rcode,
            final List<String> answers,
            final String upstream,
            final String detail) {
        outcomes_[outcome.ordinal()]++;
        final long now = clock_.getAsLong();
        final Instant at = Instant.now();
        final long micros = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - request.startNanos());
        final String client = InetAddresses.toAddrString(clientOf(request));
        rate_.add(now, outcome);
        if (outcome == Outcome.FORWARDED && upstream != null) {
            rate_.upstreamLatency(now, micros);
        }
        // Only clients that are answered: anyone else could fill it with forged addresses.
        if (isAllowed(request.client().getAddress())) {
            clients_.add(now, at, client, outcome);
        }
        final String name = request.name() == null ? "" : Names.normalize(request.name());
        log_.add(at, client, request.transport().name(), name.isEmpty() && request.name() != null ? "." : name,
                RecordTypes.name(request.type()), outcome, rcode, answers, upstream, micros, detail);
    }

}
