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
import kona.engine.metrics.Outcome;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.util.List;
import java.util.stream.Collectors;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * How an upstream answer is dropped when it's served, from upstream or the cache, and why.
 *
 * <p>{@code outcome}: {@link Outcome#BLOCKED_UPSTREAM} or {@link Outcome#REBIND}. {@code why}: for
 * the query log.
 */
/* package */ record Dropped(
        Outcome outcome,
        String why) {

    /**
     * Why an upstream answer is dropped, if it is: as dnsmasq's stop-dns-rebind, an answer pointing
     * {@code name} at a private address loses its records, leaving NOERROR and none. All of them
     * 0.0.0.0 or :: is how NextDNS and the like block a name: blocked upstream. Null for an answer
     * passed on.
     */
    /* package */ Dropped {
        checkNotNull(outcome, "Outcome cannot be null.");
        checkNotNull(why, "Why cannot be null.");
    }

    @Nullable
    /* package */ static Dropped of(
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

}
