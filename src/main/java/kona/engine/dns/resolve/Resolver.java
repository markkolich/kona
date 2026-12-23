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
import kona.engine.dns.Names;
import kona.engine.dns.Rcodes;
import kona.engine.dns.RecordTypes;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.dns.loop.NettyLoop;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.net.Cidr;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static com.google.common.base.Preconditions.checkNotNull;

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
 * served stale whenever it's asked for, and refreshed from upstream behind it. A cached answer
 * asked for near the end of its life is refreshed from upstream ahead of time, with no client
 * waiting.
 *
 * <p>Upstream is always asked with EDNS, whether the client used it or not, and each answer is
 * cached once for both: a client that sent an OPT record gets Kona's own in the answer, one that
 * didn't gets none.
 *
 * <p>Every query is recorded in the {@link QueryLog} and the {@link RateMeter}, for the pages.
 *
 * <p>{@link LocalResolver} answers from the hosts file and the rules, {@link UpstreamResolver} from
 * the cache and upstream, and {@link QueryRecorder} records every query.
 *
 * <p>Confined to the event loop, as are its cache, its log and its meter.
 */
public final class Resolver {

    private static final Logger LOG = LoggerFactory.getLogger(Resolver.class);

    /* package */ static final int CLASS_IN = 1;
    /* package */ static final int MAX_LOGGED_ANSWERS = 8;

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

    private final LocalResolver local_;
    private final QueryRecorder recorder_;
    private final UpstreamResolver upstreamResolver_;

    private LongSupplier clock_;
    private long udp_;
    private long tcp_;
    private long malformed_;
    private long failed_;
    // When a query that hit a bug was last logged (NettyLoop.now()), and how many have since.
    private long failureLoggedAt_;
    private long failuresSinceLogged_;

    /**
     * How an answer gets back to the client: the front end the query came in on implements it.
     */
    public interface Reply {

        /**
         * Sends an answer Kona made itself.
         */
        void answer(
                final Answer answer);

        /**
         * Sends an upstream answer, as is: its ID and question already the client's, and short
         * enough for it.
         */
        void relay(
                final byte[] message);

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
                    final Message response,
                    final InetSocketAddress server);

            void failed(
                    final String reason);

        }

        void forward(
                final String name,
                final int type,
                final int dnsClass,
                final boolean recursionDesired,
                final int z,
                final Request.Edns edns,
                final Callback callback);

    }

    /**
     * What the hosts file or the rules answer, without asking upstream.
     *
     * <p>{@code outcome}: {@link Outcome#HOSTS}, {@link Outcome#BLOCKED} or {@link Outcome#LOCAL}.
     * {@code detail}: why, for the query log, or null.
     */
    public record Local(
            Outcome outcome,
            Answer answer,
            @Nullable String detail) {

        public Local {
            checkNotNull(outcome, "Outcome cannot be null.");
            checkNotNull(answer, "Answer cannot be null.");
        }

    }

    /**
     * What a question would get now, for the lookup page: how it would be answered, and with what.
     *
     * <p>{@code outcome}: how. {@code detail}: why, or null. {@code answers}: the answer's records,
     * briefly (empty for one that has to go upstream).
     */
    public record Preview(
            Outcome outcome,
            @Nullable String detail,
            List<String> answers) {

        public Preview {
            checkNotNull(outcome, "Outcome cannot be null.");
            checkNotNull(answers, "Answers cannot be null.");
        }

    }

    /**
     * Counts since startup.
     *
     * <p>{@code udp}: queries over UDP. {@code tcp}: queries over TCP. {@code outcomes}: queries by
     * how they were answered, in {@link Outcome}'s order. {@code malformed}: messages that couldn't
     * be read as a query. {@code failed}: queries that couldn't be answered because of a bug
     * ({@link #failed}). {@code pending}: questions waiting on upstream now.
     * {@code blockedFromCache}: queries blocked upstream (or dropped as rebinding) answered from
     * the cache: counted in {@code outcomes} as blocked upstream, but answered here.
     * {@code prefetched}: cached answers refreshed from upstream ahead of their expiry.
     * {@code expiredRefreshed}: expired answers served stale and refreshed from upstream behind
     * them (the cache's serve-expired).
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

        public Counters {
            checkNotNull(outcomes, "Outcomes cannot be null.");
        }

        public long queries() {
            return udp + tcp;
        }

        public long count(
                final Outcome outcome) {
            return outcomes.get(outcome.ordinal());
        }

    }

    /**
     * A resolver with the hosts file it starts with.
     *
     * <p>{@code rules}: what's answered here, and what isn't passed on. {@code hostsTtlSeconds}:
     * the TTL of answers from the hosts file (dnsmasq's local-ttl). {@code maxPending}: the most
     * distinct questions waiting on upstream at once. {@code maxPendingPerClient}: the most of them
     * one client ({@link #clientOf}) may have asked. {@code allowed}: the networks queries are
     * answered for. {@code clientSubnetFrom}: the forwarders whose queries are counted as from the
     * address in their Client Subnet option (RFC 7871), e.g. a VPN server that sends every device's
     * DNS from its own address.
     */
    public Resolver(
            final Rules rules,
            final long hostsTtlSeconds,
            final int maxPending,
            final int maxPendingPerClient,
            final List<Cidr> allowed,
            final List<Cidr> clientSubnetFrom,
            final Upstream upstream,
            final ResponseCache cache,
            final QueryLog log,
            final RateMeter rate,
            final ClientHistory clients,
            final EtcHosts hosts) {
        clock_ = NettyLoop::now;
        failureLoggedAt_ = Long.MIN_VALUE;

        // The parts read the clock through now(), so a clock set later reaches them too.
        local_ = new LocalResolver(rules, hostsTtlSeconds, hosts);
        recorder_ = new QueryRecorder(allowed, clientSubnetFrom, log, rate, clients, this::now);
        upstreamResolver_ = new UpstreamResolver(rules, maxPending, maxPendingPerClient, upstream, cache, rate,
                recorder_, this::now);
    }

    public void setHosts(
            final EtcHosts hosts) {
        local_.setHosts(hosts);
    }

    public EtcHosts getHosts() {
        return local_.getHosts();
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
        return recorder_.isAllowed(address);
    }

    /**
     * Whether {@code address} is a forwarder in {@code clientSubnetFrom}, which sends other devices'
     * queries from its own address: the TCP listener doesn't hold it to one client's share of
     * connections.
     */
    public boolean isForwarder(
            final InetAddress address) {
        return recorder_.isForwarder(address);
    }

    /**
     * Who a query is from, for the query log and the clients' history: the address in its Client
     * Subnet option when it comes from a forwarder Kona trusts with one, else where it came from.
     * Only these records change: answers go to where the query came from, and the allow list is
     * checked against that too.
     */
    public InetAddress clientOf(
            final Request request) {
        return recorder_.clientOf(request);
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

        final InetAddress clientAddress = request.client().getAddress();
        if (!isAllowed(clientAddress)) {
            // Not answered at all, as dnsmasq ignores queries from other networks: no reflection.
            recorder_.record(request, Outcome.REFUSED, "", ImmutableList.of(), null, "not from an allowed network");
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
            final Local found = local.get();
            final Answer answer = found.answer();
            reply.answer(answer);
            recorder_.record(request, found.outcome(), Rcodes.name(answer.rcode()), summaries(answer), null,
                    found.detail());
            return;
        }

        upstreamResolver_.resolve(name, request, reply);
    }

    /**
     * What the hosts file and the rules answer for a question, if they do.
     */
    public Optional<Local> local(
            final String name,
            final int type) {
        return local_.local(name, type);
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

        return upstreamResolver_.preview(name, type);
    }

    public Counters counters() {
        return new Counters(udp_, tcp_, recorder_.outcomes(), malformed_, failed_, upstreamResolver_.pending(),
                upstreamResolver_.blockedFromCache(), upstreamResolver_.prefetched(),
                upstreamResolver_.expiredRefreshed());
    }

    /**
     * Forgets the cached answers to {@code name}'s {@code type} records, whatever else they were
     * cached under (DO, CD), and asks upstream for each again now, with no client waiting, as
     * a prefetch does: clients asking meanwhile wait on that question, and its answer is cached as
     * any other. What the cache page's refresh does, after a name is allowed upstream, say. One
     * already being asked isn't asked twice; with {@code max-pending} questions waiting on upstream,
     * the rest are only forgotten, and the next client to ask asks.
     *
     * <p>Returns how many cached answers were forgotten; 0 if there were none.
     */
    public int refresh(
            final String name,
            final int type) {
        return upstreamResolver_.refresh(name, type);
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
        return Optional.ofNullable(Dropped.of(rules, name, response)).map(Dropped::outcome);
    }

    private long now() {
        return clock_.getAsLong();
    }

    private void refuse(
            final Request request,
            final Reply reply,
            final int rcode,
            final String why) {
        reply.answer(Answer.of(rcode));
        recorder_.record(request, Outcome.REFUSED, Rcodes.name(rcode), ImmutableList.of(), null, why);
    }

    private static List<String> summaries(
            final Answer answer) {
        return answer.records().stream()
                .map(r -> r.address() != null ? InetAddresses.toAddrString(r.address()) : "PTR " + r.target())
                .collect(ImmutableList.toImmutableList());
    }

}
