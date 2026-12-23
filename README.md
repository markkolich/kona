# 🌺 Kona DNS

A pure-Java DNS server for a home network.

It answers the names in `/etc/hosts` itself (the LAN's devices, and a blocklist of names pointed at `0.0.0.0`),
forwards everything else to upstream servers (e.g., NextDNS), and shows every query live in a control panel.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/overview-dark.png">
    <img src="docs/overview-light.png" alt="Kona's overview: queries per second live, how they were answered, the latest queries and the names, blocked names and clients asked most" width="100%">
  </picture>
</p>

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/queries-dark.png">
    <img src="docs/queries-light.png" alt="The queries page: every query as it arrives, who asked, how it was answered and how long it took" width="100%">
  </picture>
</p>

## Features

- **Your hosts file is the source of truth.** The LAN's names and a blocklist are
  answered straight from `/etc/hosts`, reverse lookups too, and re-read within seconds of a change. A
  name in it is answered for every record type, so a blocked name does not hit the upstream.
- **Every query, live.** A control panel shows each query as it arrives: which device asked (named from
  the hosts file), how it was answered (hosts file, blocked, cached, forwarded, blocked upstream), the
  answer and how long it took, with queries per second live, the last 24 hours with upstream's latency
  through the day, and the names, blocked names and clients asked most. Each device has a page of its
  own, with its last 24 hours. Devices behind a forwarder that names them, as a VPN server can for its
  devices (EDNS Client Subnet), show up as themselves rather than as the forwarder. A lookup shows how
  any name would be answered, without asking anyone.
- **Any upstream, all at once.** Every question goes to each upstream server (NextDNS, Cloudflare, ...)
  at once and the first good answer wins, so one slow or failed server costs nothing; answers too big
  for UDP are asked again over TCP. Answers are cached for their TTL, counted down as they're served.
- **Keeps answering when upstream doesn't.** An answer is kept for a day past its TTL (`kona.cache.stale`),
  and if upstream then fails the question (no answer in time, SERVFAIL or REFUSED), Kona serves the
  expired answer with a 30 s TTL instead of failing (RFC 8767's "serve stale"), and for 30 s after
  without waiting on upstream again. With `kona.cache.serve-expired`, an expired answer is served at
  once whenever it's asked for, and refreshed from upstream behind it. Answers in use are refreshed
  before they expire (`kona.cache.prefetch`), so popular names rarely wait on upstream at all. One copy
  of an answer serves clients with EDNS and without.
- **Private on the way out (DNS over TLS).** With `kona.upstream.tls-name` set, every question goes to
  the upstream servers over TLS (RFC 7858) instead of in plain DNS, so nothing on the way, your ISP
  included, can see or change the questions and answers. Each server gets one connection, kept open
  and reused for every question, its certificate checked for that name (also sent as SNI).
- **What's in the house stays in the house.** Plain names, reverse lookups of private addresses, your
  local domains and the domains set aside for local use (`.local`, `.lan`, `home.arpa`,
  `resolver.arpa`, ...) are not forwarded, and upstream queries carry no client subnet.
- **DNS rebinding protection.** Upstream answers pointing a public name at a private address, IPv4 or
  IPv6, are dropped.
- **Hardened against spoofing and floods.** Each upstream query gets a random ID and source port and
  its answer must match; identical questions in flight share one upstream query, and no one client
  can take every question waiting on upstream from the others; only private networks are answered,
  and UDP answers are capped at 1232 bytes, so Kona can't be used for amplification. TCP connections
  are limited, overall and per client (at the limit, the one longest without a query makes room for
  a new one), time out when idle or when a query begun isn't finished in time, and are read no
  faster than their answers are.
- **A drop-in for dnsmasq.** dnsmasq's usual DNS options have their equivalents (below), on UDP and
  TCP port 53.
- **Fast on Linux.** Netty's native epoll transport, receiving queries in batches with `recvmmsg` and
  sending answers with `sendmmsg`, on one thread with no locks. One runnable JAR, Java 25.

## Replacing dnsmasq

It replaces dnsmasq's DNS, option for option:

| dnsmasq | Kona |
|---|---|
| `interface=eth0`, `--local-service` | `kona.dns.bind = "0.0.0.0:53"`, `kona.dns.allow` (private ranges) |
| `/etc/hosts`, `local-ttl=7200` | `kona.hosts.file`, `kona.hosts.ttl = 2h`; re-read within seconds of a change, no SIGHUP |
| `server=...`, `no-resolv`, `all-servers` | `kona.upstream.servers`: every server asked at once, the first good answer used |
| `cache-size`, `min-cache-ttl`, `no-negcache` | `kona.cache.size`, `min-ttl`, `negative = false` (to cache "not found" answers: `negative = true`) |
| `neg-ttl` | `kona.cache.no-records-without-soa-ttl` (for "no records" answers to AAAA and HTTPS questions only; other types, and "not found" answers, without an SOA aren't kept) |
| `use-stale-cache` | `kona.cache.serve-expired = true`, `kona.cache.stale = 1d`: served stale and refreshed from upstream behind it; with `serve-expired = false`, served only once upstream fails |
| `domain-needed`, `bogus-priv` | `kona.rules.domain-needed`, `bogus-priv` (on by default) |
| `local=/foobar.local/` | `kona.rules.local-domains = ["foobar.local"]` |
| `stop-dns-rebind`, `rebind-localhost-ok`, `rebind-domain-ok` | `kona.rules.rebind-protection`, `rebind-localhost-ok`, `rebind-ok-domains` |

`tools/kona.conf.example` is a typical `/etc/dnsmasq.conf`, translated.

Where Kona differs on purpose: a name in the hosts file is answered for every record type (AAAA, HTTPS
and the rest with no records), so a blocked name does not hit the upstream; dnsmasq 2.80 forwarded the types
it didn't have. And names in domains no public resolver has anything for are never sent upstream
either, unless the hosts file has them: those set aside for local use (`local`, `home.arpa`, `internal`,
`localhost`, `resolver.arpa`, ...) and the ones routers use (`lan`, `home`, `corp`, `localdomain`),
in `kona.rules.reserved-domains`.

## The control panel

In dev, access the admin control view at http://localhost:8080/kona/.

- **Overview**: queries in the last minute, how many were answered here (hosts file, cache, local names)
  and blocked, upstream latency, a live chart of queries per second, a chart of the last 24 hours
  (answered here, by upstream, blocked, and upstream's median round trip as a dashed line), the shares
  of queries answered from the cache and the hosts file, each upstream server's response time and failures, the latest
  queries, and the names, blocked names and clients asked most.
- **Queries**: every query as it arrives, with who asked, how it was answered (hosts file, blocked,
  cached, forwarded, blocked upstream, ...), the answer and how long it took. Pause and filter.
- **Clients**: every device asking Kona, named from the hosts file, busiest first, each with its last 24
  hours; and a page for each, with its numbers, its chart, its latest queries and the names it asks
  most.
- **Hosts file**: what was read, and a lookup that says how Kona would answer any name, without asking
  anyone.
- **Configuration** and **Diagnostics**: every setting and where it was set; counters, the cache,
  and each upstream server's answers, errors and round trip.

Everything is in the JSON API under `/kona/api/v1`, e.g. `curl -u foobar http://localhost:8080/kona/api/v1/queries`.

The control panel and the API ask for a username and password (HTTP Basic): your browser asks once and
sends them with every request after, and curl takes them as `-u <username>`. List each user under
`kona.api.users`, with a bcrypt hash of their password. Make it
with `tools/HashPassword.java` (other tools' `$2b$` and `$2y$` hashes are refused):

```
java -cp dist/kona-0.1-runnable.jar tools/HashPassword.java
```

```
kona.api.users = [{ username = "foobar", password = "$2a$12$..." }]
```

With no users, every page and API request is refused. They also answer only the hosts in
`kona.api.allowed-hosts` (localhost, 127.0.0.1 and ::1 to start with), so a web page can't point a name
of its own at Kona (DNS rebinding): add the address you open the control panel at. Opened at any other,
it answers 403, "Invalid Host".

## Asking upstream over TLS

To keep your ISP from seeing every name your house looks up, ask the upstream servers over TLS. For
NextDNS (the configuration ID is on its setup page):

```hocon
kona.upstream {
  servers = ["45.90.28.0", "45.90.30.0"]
  tls-name = "abc123.dns.nextdns.io"
}
```

The name tells NextDNS whose configuration to use, so no linked IP is needed. For Cloudflare, use
`servers = ["1.1.1.1", "1.0.0.1"]` and `tls-name = "cloudflare-dns.com"`. The port is 853 unless a
server gives its own. Each server's certificate is checked against the JVM's trusted certificates
(not for revocation, which the JVM doesn't check by default), and a server that fails the check gets
no question. The Diagnostics page shows each server's connections and how many failed.

TLS needs the right time: with the clock wrong, a certificate looks expired or not yet valid. So where
the machine gets its time from mustn't depend on looking names up through Kona: give NTP an IP
address (for systemd-timesyncd, `NTP=` in `/etc/systemd/timesyncd.conf`).

## Running it

```bash
mvn clean package
java -Dconfig.file=$HOME/.config/kona/kona-dev.conf -jar dist/kona-0.1-runnable.jar
dig -p 1053 @127.0.0.1 example.com
```

In IntelliJ, run `kona-dev (localhost:8080)`. Development listens for DNS on `127.0.0.1:1053`, so it
does not need root.

With `kona.state.dir` set, Kona keeps its cache, the last 24 hours, each client's history and the query
log across restarts: saved there every minute and when it stops, as `kona.state.json` (`jq` reads it),
and read back when it starts, aged by the time it was down. `tools/kona.service` uses `/run/kona`, a RAM
disk systemd keeps for Kona across restarts and deploys and clears on reboot; in development, `~/.local/state/kona`.

## Licensing

Copyright (c) 2027 <a href="https://mark.koli.ch">Mark S. Kolich</a>.

All code in this project is freely available for use and redistribution under the
<a href="https://opensource.org/license/mit">MIT License</a>.

See [LICENSE](LICENSE) for details.
