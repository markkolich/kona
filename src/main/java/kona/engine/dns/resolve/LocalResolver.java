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
import kona.engine.dns.Names;
import kona.engine.dns.Rcodes;
import kona.engine.dns.RecordTypes;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.Outcome;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.List;
import java.util.Optional;

/**
 * What {@link Resolver} answers without asking upstream: the names in the hosts file, and their
 * addresses' reverse lookups; then, by the {@link Rules}, "not found" for the names that mustn't
 * leave the house (a local domain, a plain name, a reverse lookup of a private address).
 *
 * <p>Confined to the event loop.
 */
/* package */ final class LocalResolver {

    private final Rules rules_;
    private final long hostsTtlSeconds_;

    private EtcHosts hosts_;

    /**
     * Answers from {@code hosts} to start with, their TTL {@code hostsTtlSeconds}, and by
     * {@code rules}.
     */
    /* package */ LocalResolver(
            final Rules rules,
            final long hostsTtlSeconds,
            final EtcHosts hosts) {
        rules_ = rules;
        hostsTtlSeconds_ = hostsTtlSeconds;
        hosts_ = hosts;
    }

    /* package */ void setHosts(
            final EtcHosts hosts) {
        hosts_ = hosts;
    }

    /* package */ EtcHosts getHosts() {
        return hosts_;
    }

    /**
     * What the hosts file and the rules answer for a question, if they do.
     */
    /* package */ Optional<Resolver.Local> local(
            final String name,
            final int type) {
        final Optional<EtcHosts.Entry> entry = hosts_.lookup(name);
        if (entry.isPresent()) {
            return Optional.of(fromHosts(entry.get(), type));
        }

        final Optional<String> host = Names.reverseAddress(name).flatMap(hosts_::nameOf);
        if (host.isPresent()) {
            if (type == RecordTypes.PTR || type == RecordTypes.ANY) {
                return Optional.of(new Resolver.Local(Outcome.HOSTS, new Answer(Rcodes.NOERROR, true,
                        ImmutableList.of(new Answer.Record(RecordTypes.PTR, hostsTtlSeconds_, null, host.get()))),
                        null));
            }

            return Optional.of(new Resolver.Local(Outcome.HOSTS, new Answer(Rcodes.NOERROR, true, ImmutableList.of()),
                    "no " + RecordTypes.name(type) + " record in the hosts file"));
        }

        final Optional<Names.ReverseNetwork> network = Names.reverseNetwork(name);
        if (rules_.bogusPriv() && network.isPresent() && Rules.isPrivate(network.get().network())) {
            // A network the hosts file has addresses in exists, with nothing of its own: "not
            // found" would tell a client that caches it (RFC 8020) that its addresses don't exist.
            if (!network.get().below() && hosts_.hasAddressIn(network.get().network())) {
                return Optional.of(new Resolver.Local(Outcome.LOCAL,
                        new Answer(Rcodes.NOERROR, true, ImmutableList.of()),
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

    private Resolver.Local fromHosts(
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
            if (none != null) {
                return new Resolver.Local(Outcome.BLOCKED, answer, none);
            }

            final InetAddress blockedAs = entry.addresses().get(0);
            return new Resolver.Local(Outcome.BLOCKED, answer, "in the hosts file as "
                    + InetAddresses.toAddrString(blockedAs));
        }

        return new Resolver.Local(Outcome.HOSTS, answer, none);
    }

    private Answer.Record hostsRecord(
            final InetAddress address) {
        final int type = address instanceof Inet4Address ? RecordTypes.A : RecordTypes.AAAA;
        return new Answer.Record(type, hostsTtlSeconds_, address, null);
    }

    private static Resolver.Local notFound(
            final String why) {
        return new Resolver.Local(Outcome.LOCAL, new Answer(Rcodes.NXDOMAIN, true, ImmutableList.of()), why);
    }

}
