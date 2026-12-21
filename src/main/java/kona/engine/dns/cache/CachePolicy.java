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

package kona.engine.dns.cache;

import com.google.common.collect.ImmutableSet;
import kona.engine.dns.Message;
import kona.engine.dns.Rcodes;
import kona.engine.dns.RecordTypes;

import javax.annotation.Nullable;
import java.util.OptionalLong;
import java.util.Set;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Which upstream answers {@link ResponseCache} keeps, and for how long: NOERROR with records, and,
 * if {@code negative}, NXDOMAIN or no records for the type, for their SOA's negative TTL (RFC
 * 2308). TTLs are raised to {@code minTtlSeconds} and capped at {@code maxTtlSeconds}; a negative
 * answer's are raised apart, a "no records" answer's to {@code noRecordsMinTtlSeconds} and a "not
 * found" one's to {@code notFoundMinTtlSeconds}. A "no records" answer to an AAAA or HTTPS question
 * with no SOA is kept only with {@code noRecordsWithoutSoaTtlSeconds}, as if its SOA said that; of
 * any other type it isn't kept ({@link #NO_SOA_KEPT_TYPES}).
 */
final class CachePolicy {

    /**
     * The question types whose "no records" answers without an SOA are kept for
     * {@code noRecordsWithoutSoaTtlSeconds}: what NextDNS answers that way for a name it blocks.
     * Only these, so an empty answer of another type (an A record, say, from a server having a bad
     * moment) isn't kept that long.
     */
    private static final Set<Integer> NO_SOA_KEPT_TYPES = ImmutableSet.of(RecordTypes.AAAA, RecordTypes.HTTPS);

    private final long minTtlSeconds_;
    private final long maxTtlSeconds_;
    private final boolean negative_;
    private final long noRecordsMinTtlSeconds_;
    private final long notFoundMinTtlSeconds_;
    private final long noRecordsWithoutSoaTtlSeconds_;

    /**
     * An answer as it's kept.
     *
     * <p>{@code message}: the answer, its TTLs as they're stored. {@code lifetimeSeconds}: how long
     * it's kept.
     */
    /* package */ record Kept(
            Message message,
            long lifetimeSeconds) {

        /* package */ Kept {
            checkNotNull(message, "Message cannot be null.");
        }

    }

    /**
     * The policy for {@link ResponseCache}'s settings of the same names.
     */
    /* package */ CachePolicy(
            final long minTtlSeconds,
            final long maxTtlSeconds,
            final boolean negative,
            final long noRecordsMinTtlSeconds,
            final long notFoundMinTtlSeconds,
            final long noRecordsWithoutSoaTtlSeconds) {
        minTtlSeconds_ = minTtlSeconds;
        maxTtlSeconds_ = maxTtlSeconds;
        negative_ = negative;
        noRecordsMinTtlSeconds_ = Math.max(0L, noRecordsMinTtlSeconds);
        notFoundMinTtlSeconds_ = Math.max(0L, notFoundMinTtlSeconds);
        noRecordsWithoutSoaTtlSeconds_ = Math.max(0L, noRecordsWithoutSoaTtlSeconds);
    }

    /**
     * How {@code response}, an upstream answer to a question of {@code type} without its OPT
     * record, is kept, or null if it isn't.
     */
    @Nullable
    /* package */ Kept keep(
            final int type,
            final Message response) {
        final OptionalLong lifetime;
        final Message stored;
        if (response.rcode() == Rcodes.NOERROR && response.answerCount() > 0) {
            stored = response.withTtls(this::clamp);
            lifetime = stored.minTtl();
        } else if (negative_ && (response.rcode() == Rcodes.NXDOMAIN || response.rcode() == Rcodes.NOERROR)) {
            final OptionalLong negativeTtl = negativeTtl(type, response);
            if (negativeTtl.isEmpty()) {
                return null;
            }

            // NOERROR here is no records of the type; NXDOMAIN, no such name.
            final long floor = response.rcode() == Rcodes.NOERROR ? noRecordsMinTtlSeconds_ : notFoundMinTtlSeconds_;
            final long ttl = Math.min(Math.max(negativeTtl.getAsLong(), floor), maxTtlSeconds_);
            stored = response.withTtls(t -> Math.min(Math.max(t, floor), ttl));
            lifetime = OptionalLong.of(ttl);
        } else {
            return null;
        }

        if (lifetime.isEmpty() || lifetime.getAsLong() <= 0L) {
            return null;
        }

        return new Kept(stored, lifetime.getAsLong());
    }

    /**
     * How long a negative answer may be kept: its SOA's negative TTL; or, for a "no records" answer
     * to an AAAA or HTTPS question with no SOA, {@code noRecordsWithoutSoaTtlSeconds}, if set; or
     * empty, not to keep it.
     */
    private OptionalLong negativeTtl(
            final int type,
            final Message response) {
        final OptionalLong fromSoa = response.negativeTtl();
        if (fromSoa.isPresent() || response.rcode() != Rcodes.NOERROR || noRecordsWithoutSoaTtlSeconds_ == 0L
                || !NO_SOA_KEPT_TYPES.contains(type)) {
            return fromSoa;
        }

        return OptionalLong.of(noRecordsWithoutSoaTtlSeconds_);
    }

    private long clamp(
            final long ttl) {
        return Math.min(maxTtlSeconds_, Math.max(minTtlSeconds_, ttl));
    }

}
