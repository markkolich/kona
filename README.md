# 🌺 Kona DNS

A DNS server for a home network, in Java: it answers the names in `/etc/hosts` itself (the LAN's
devices, and a blocklist of names pointed at `0.0.0.0`), forwards everything else to upstream servers
(NextDNS, say), and shows every query live in a control panel.

It replaces dnsmasq's DNS on a Pi, option for option:

| dnsmasq | Kona |
|---|---|
| `interface=eth0`, `--local-service` | `kona.dns.bind = "0.0.0.0:53"`, `kona.dns.allow` (private ranges) |
| `/etc/hosts`, `local-ttl=7200` | `kona.hosts.file`, `kona.hosts.ttl = 2h`; re-read within seconds of a change, no SIGHUP |
| `server=...`, `no-resolv`, `all-servers` | `kona.upstream.servers`: every server asked at once, the first good answer used |
| `cache-size`, `min-cache-ttl`, `no-negcache` | `kona.cache.size`, `min-ttl`, `negative = false` |
| `domain-needed`, `bogus-priv` | `kona.rules.domain-needed`, `bogus-priv` (on by default) |
| `local=/kolich.local/` | `kona.rules.local-domains = ["kolich.local"]` |
| `stop-dns-rebind`, `rebind-localhost-ok`, `rebind-domain-ok` | `kona.rules.rebind-protection`, `rebind-localhost-ok`, `rebind-ok-domains` |

`tools/kona.conf.example` is the Pi's `/etc/dnsmasq.conf`, translated.

Where Kona differs on purpose: a name in the hosts file is answered for every record type (AAAA, HTTPS
and the rest with no records), so a blocked name never goes upstream; dnsmasq 2.80 forwarded the types
it didn't have. And names in domains no public resolver has anything for are never sent upstream
either, unless the hosts file has them: those set aside for local use (`local`, `home.arpa`, `internal`,
`localhost`, `resolver.arpa`, ...) and the ones routers use (`lan`, `home`, `corp`, `localdomain`),
in `kona.rules.reserved-domains`. Asking NextDNS about `nas.lan` only tells it what's in the house.

## The control panel

`http://localhost:8080/kona/` (port 8084 on the Pi):

- **Overview**: queries in the last minute, how many were answered here (hosts file, cache, local names)
  and blocked, upstream latency, a live chart of queries per second, the latest queries, and the names,
  blocked names and clients asked most.
- **Queries**: every query as it arrives, with who asked, how it was answered (hosts file, blocked,
  cached, forwarded, blocked upstream, ...), the answer and how long it took. Pause and filter.
- **Hosts file**: what was read, and a lookup that says how Kona would answer any name, without asking
  anyone.
- **Configuration** and **Diagnostics**: every setting with its dnsmasq equivalent; counters, the cache,
  and each upstream server's answers, errors and round trip.

Everything is in the JSON API under `/kona/api/v1`, e.g. `curl http://localhost:8080/kona/api/v1/queries`.

## Running it

```bash
mvn clean package
java -Dconfig.file=$HOME/kona-dev.conf -jar dist/kona-0.1-runnable.jar
dig -p 1053 @127.0.0.1 example.com
```

In IntelliJ, run `kona-dev (localhost:8080)`. Development listens for DNS on `127.0.0.1:1053`, so it
needs no root.

## On the Pi

Kona follows the `/opt/<app>` layout of the other services there; `tools/kona.service` is the systemd unit,
with the steps to switch from dnsmasq (and back). Port 53 needs root or `CAP_NET_BIND_SERVICE`, and the
Pi's own `/etc/resolv.conf` should keep pointing at 127.0.0.1.

## License

MIT; see [LICENSE](LICENSE).
