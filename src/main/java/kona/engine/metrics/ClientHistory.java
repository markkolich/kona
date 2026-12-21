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

package kona.engine.metrics;

import com.google.common.collect.ImmutableList;
import kona.util.LruMap;

import javax.annotation.Nullable;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Each client's queries: every quarter of an hour of the last 24 hours, by where they were
 * answered (here, upstream, blocked, as {@link RateMeter} counts them), and in all since Kona
 * started, with when it was first and last seen. The Clients pages. In memory only.
 *
 * <p>At most {@link #MAX_CLIENTS}: past that, the client heard from longest ago goes, so a flood of
 * forged source addresses can't grow it.
 *
 * <p>Times for the buckets are the event loop's monotonic milliseconds. Confined to the event loop.
 */
public final class ClientHistory {

    public static final long QUARTER_MILLIS = 15L * 60_000L;

    public static final int QUARTERS = 24 * 4;

    public static final int MAX_CLIENTS = 512;

    private static final int SERIES = Outcome.Series.values().length;

    private final LruMap<String, Client> clients_;

    /**
     * One client, as the pages read it.
     *
     * <p>{@code client}: its address. {@code firstSeen}: when it first asked anything since Kona
     * started. {@code lastSeen}: when it last asked. {@code here}: queries answered here since Kona
     * started. {@code upstream}: queries answered by upstream. {@code blocked}: queries blocked.
     * {@code hereQuarters}: queries answered here each quarter hour of the last 24 hours, oldest
     * first, the quarter under way last. {@code upstreamQuarters}: the same, answered by upstream.
     * {@code blockedQuarters}: the same, blocked.
     */
    public record Snapshot(
            String client,
            Instant firstSeen,
            Instant lastSeen,
            long here,
            long upstream,
            long blocked,
            @Nullable List<Long> hereQuarters,
            @Nullable List<Long> upstreamQuarters,
            @Nullable List<Long> blockedQuarters) {

        public Snapshot {
            checkNotNull(client, "Client cannot be null.");
            checkNotNull(firstSeen, "First seen cannot be null.");
            checkNotNull(lastSeen, "Last seen cannot be null.");
        }

        public long queries() {
            return here + upstream + blocked;
        }

        public long lastDay() {
            return sum(hereQuarters) + sum(upstreamQuarters) + sum(blockedQuarters);
        }

        private static long sum(
                final List<Long> values) {
            return values.stream().mapToLong(Long::longValue).sum();
        }

    }

    private static final class Client {

        private final long[][] quarters_;
        private final long[] totals_;
        private final Instant firstSeen_;

        private Instant lastSeen_;
        private long quarter_;

        private Client(
                final long now,
                final Instant at) {
            quarters_ = new long[SERIES][QUARTERS];
            totals_ = new long[SERIES];

            quarter_ = Math.floorDiv(now, QUARTER_MILLIS);
            firstSeen_ = at;
            lastSeen_ = at;
        }

        private void advance(
                final long now) {
            final long quarter = Math.floorDiv(now, QUARTER_MILLIS);
            if (quarter <= quarter_) {
                return;
            }

            final long skipped = Math.min(quarter - quarter_, QUARTERS);
            for (long q = quarter - skipped + 1; q <= quarter; q++) {
                for (final long[] series : quarters_) {
                    series[slot(q)] = 0L;
                }
            }

            quarter_ = quarter;
        }

        private Snapshot snapshot(
                final String client,
                final long now) {
            advance(now);
            return new Snapshot(client, firstSeen_, lastSeen_, totals_[Outcome.Series.HERE.ordinal()],
                    totals_[Outcome.Series.UPSTREAM.ordinal()], totals_[Outcome.Series.BLOCKED.ordinal()],
                    quarters(Outcome.Series.HERE), quarters(Outcome.Series.UPSTREAM),
                    quarters(Outcome.Series.BLOCKED));
        }

        private List<Long> quarters(
                final Outcome.Series series) {
            final ImmutableList.Builder<Long> quarters = ImmutableList.builderWithExpectedSize(QUARTERS);
            for (long q = quarter_ - QUARTERS + 1; q <= quarter_; q++) {
                quarters.add(quarters_[series.ordinal()][slot(q)]);
            }

            return quarters.build();
        }

    }

    public ClientHistory() {
        // The least recently used entry is the client heard from longest ago.
        clients_ = new LruMap<>(MAX_CLIENTS);
    }

    /**
     * A query from {@code client}, answered as {@code outcome}.
     */
    public void add(
            final long now,
            final Instant at,
            final String client,
            final Outcome outcome) {
        final Client entry = clients_.computeIfAbsent(client, c -> new Client(now, at));
        entry.advance(now);
        final int series = outcome.getSeries().ordinal();
        entry.quarters_[series][slot(entry.quarter_)]++;
        entry.totals_[series]++;

        entry.lastSeen_ = at;
    }

    /**
     * Every client, in no particular order.
     */
    public List<Snapshot> snapshots(
            final long now) {
        // Iterating doesn't reorder the clients; get() would.
        return clients_.entrySet().stream()
                .map(e -> e.getValue().snapshot(e.getKey(), now))
                .collect(ImmutableList.toImmutableList());
    }

    /**
     * One client, without counting as hearing from it.
     */
    public Optional<Snapshot> snapshot(
            final long now,
            final String client) {
        return clients_.entrySet().stream()
                .filter(e -> e.getKey().equals(client))
                .findFirst()
                .map(e -> e.getValue().snapshot(client, now));
    }

    /**
     * Puts back clients as {@link #snapshots} gave them, {@code elapsedQuarters} ago (by the wall
     * clock), each quarter hour that much further back and what's now older than 24 hours left out;
     * their totals and when they were first and last seen as they were. In the order given, which
     * was the order they were last heard from.
     */
    public void restore(
            final List<Snapshot> clients,
            final long now,
            final long elapsedQuarters) {
        for (final Snapshot saved : clients) {
            if (saved.hereQuarters().size() != QUARTERS || saved.upstreamQuarters().size() != QUARTERS
                    || saved.blockedQuarters().size() != QUARTERS) {
                continue;
            }

            final Client client = new Client(now, saved.firstSeen());
            client.lastSeen_ = saved.lastSeen();
            client.totals_[Outcome.Series.HERE.ordinal()] = saved.here();
            client.totals_[Outcome.Series.UPSTREAM.ordinal()] = saved.upstream();
            client.totals_[Outcome.Series.BLOCKED.ordinal()] = saved.blocked();
            for (int i = 0; i < QUARTERS; i++) {
                final long quarter = client.quarter_ - elapsedQuarters - (QUARTERS - 1 - i);
                if (quarter <= client.quarter_ - QUARTERS || quarter > client.quarter_) {
                    continue;
                }

                client.quarters_[Outcome.Series.HERE.ordinal()][slot(quarter)] += saved.hereQuarters().get(i);
                client.quarters_[Outcome.Series.UPSTREAM.ordinal()][slot(quarter)] += saved.upstreamQuarters().get(i);
                client.quarters_[Outcome.Series.BLOCKED.ordinal()][slot(quarter)] += saved.blockedQuarters().get(i);
            }

            clients_.put(saved.client(), client);
        }
    }

    public int size() {
        return clients_.size();
    }

    private static int slot(
            final long quarter) {
        return (int) Math.floorMod(quarter, (long) QUARTERS);
    }

}
