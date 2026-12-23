# CLAUDE.md

This file provides guidance to Claude Code when working with this repository.

## Project Overview

Kona: a DNS server for the home network, a replacement for dnsmasq. Java 25, Curacao 9.1.0 on
Jetty 12 (EE11), Netty 4.2 for all DNS I/O, single fat JAR. It answers names in `/etc/hosts` (the LAN's
names and any blocklist kept there) itself, forwards everything else upstream (NextDNS, say), and serves
a Vue control panel that shows every query live.

## Build & Run Commands

```bash
mvn clean package                 # → dist/kona-0.1-runnable.jar (runs tests, checkstyle, PMD, Vite build)
mvn test                          # end-to-end tests boot the full stack against fake upstream servers
mvn test -Dtest=ForwardingEndToEndTest
mvn test -Dskip.installnodenpm -Dskip.npm   # backend only, no front end build
java -cp dist/kona-0.1-runnable.jar tools/HashPassword.java   # bcrypt hash for kona.api.users
# The suite on Linux aarch64, so it runs on epoll: macOS is always NIO.
docker run --rm -v ~/.m2:/root/.m2 -v "$PWD":/src:ro maven:3.9-eclipse-temurin-25 bash -c \
  'mkdir /work && cd /src && tar --exclude=./src/main/webapp/node --exclude=./src/main/webapp/node_modules \
  --exclude=./target --exclude=./dist -cf - . | tar -C /work -xf - && cd /work && mvn -o test -Dskip.installnodenpm -Dskip.npm'
java -Dconfig.file=$HOME/.config/kona/kona-dev.conf -jar dist/kona-0.1-runnable.jar
dig -p 1053 @127.0.0.1 example.com
open http://localhost:8080/kona/
cd src/main/webapp && PATH="$PWD/node:$PATH" npm run dev   # Vite dev server (HMR) on :5173
```

With the dev server running, start Kona with `-Dkona.vite.dev-server=http://localhost:5173` and the pages
load from it with hot module replacement.

IntelliJ run configurations are shared in `.run/`: `kona-dev (localhost:8080)` and `All in kona`. The first
loads `~/.config/kona/kona-dev.conf` (DNS on 127.0.0.1:1053, forwarding to NextDNS), kept out of the repo because it names
the NextDNS profile's linked IPs; `tools/kona-dev.conf.example` is a starting point.

## Architecture

- `Application` builds Jetty with curacao-jetty12-server's `CuracaoJettyServer.Builder` (context `/kona`);
  Curacao then builds every `@Component` under the `kona` boot-package. Port 8080 by default (`--port`).
- `components/dns/DnsServer` owns everything DNS: one single-threaded Netty loop (`engine/dns/loop/NettyLoop`:
  Netty's native epoll on 64-bit Linux with a 64-bit JVM, else NIO; the startup log and `/status` say
  which), the UDP and TCP listeners on `kona.dns.bind`, the `Resolver`, its `ResponseCache`, `QueryLog` and
  `RateMeter`, and the `Forwarder`. Sockets bind in the constructor, so a
  taken port fails startup. **All DNS state is confined to that one loop thread**: no locks; the HTTP API
  reads it through `DnsServer.call(...)`. The hosts file is read at startup and re-read by a watcher thread
  (`kona.hosts.reload-interval`) when its mtime or size changes, then swapped in on the loop. With
  `kona.state.dir` set (`/run/kona` in `tools/kona.service`, a RAM disk systemd keeps across restarts), the
  cache, the 24-hour history (`RateMeter`, `UpstreamMeter`), `ClientHistory` and the `QueryLog` are saved there (`kona.state.json`, JSON
  readable with jq, objects indented and arrays on one line) by `engine/state/StateFile` every
  `kona.state.save-interval` and once more in `destroy()` (copied on the loop, written on the background
  thread), and restored in the constructor before the sockets bind, aged by the wall-clock time since:
  Kona's monotonic clock starts again with each process. A missing, foreign or other-version file means
  starting afresh (`StateAcrossRestartsTest`).
- `engine/` is the DNS server itself, free of Curacao, Jetty and config; `components/` and `controllers/`
  wire it into the app.
  - `engine/dns/server/`: `UdpFrontend` and `TcpFrontend`. Netty's codec (`netty-codec-dns`) decodes client
    queries (`DatagramDnsQueryDecoder`, `TcpDnsQueryDecoder`) and encodes the answers Kona makes itself
    (`Messages.response`). `Messages.request` copies a query into a `Request`, since the query is released
    before an upstream answer arrives. In `exceptionCaught`, only a `DecoderException` is a malformed
    message (`Resolver.malformed`); anything else thrown while answering is a bug, counted on `/diagnostics`
    and logged with its stack trace at most once a minute (`Resolver.failed`; on TCP, not the connection's
    own `IOException`s).
  - `engine/dns/resolve/Resolver` (with `LocalResolver` for the hosts file and rules, `UpstreamResolver` for
    the cache and upstream, `QueryRecorder` for the counts and query log, and `Dropped`) decides, in order: allow list (`kona.dns.allow`, else no reply at all); opcode,
    question count, class and AXFR/IXFR (NOTIMP/FORMERR/REFUSED); the hosts file; `Rules` (local and reserved
    domains, plain names, private reverse lookups → NXDOMAIN, never forwarded); the cache; then upstream, with
    identical questions in flight sharing one upstream query (`PendingUpstream`). Each client
    (`QueryRecorder.clientOf`: a `client-subnet-from` forwarder's devices one by one) may have asked at
    most `kona.upstream.max-pending-per-client` of the `max-pending` questions waiting, so one asking
    for names upstream is slow to answer can't leave everyone else with SERVFAIL; joining a question
    already asked counts against no one, a prefetch or serve-expired refresh against the client whose
    query set it off (none is sent past its share: the answer is still served), and a refresh from the
    cache page against no one. Should `forward` throw, the question's place is given back and its
    client answered as if upstream had failed it; `PendingUpstream.done` takes the question's own
    waiters list, so a late or second one for an older question with the same key does nothing. Upstream answers pointing a name at
    a private address are dropped to NOERROR with no records (rebind protection; all 0.0.0.0/:: is a
    block upstream). They're cached as they came and dropped again on every hit (`Dropped.of`), so a
    name NextDNS blocks is asked of it once per TTL, not every time. Every query lands in the
    `QueryLog` with an `Outcome`.
  - `engine/dns/upstream/Forwarder`: each question gets its own UDP socket (a random port) and a random ID, goes
    to every upstream at once (dnsmasq's all-servers), and the first good answer wins; SERVFAIL/REFUSED only
    if nothing better arrives before `kona.upstream.timeout`. Answers must come from a server asked, with the
    ID and question asked; anything else counts as rejected. TC → asked again over TCP of that server.
    After the winner, the exchange keeps listening (its UDP socket, its TLS tickets) until every server
    has answered or the timeout, only to time each one for `UpstreamMeter`; a server still silent then
    counts as a timeout even though another's answer was used. Always asked with EDNS (the Resolver's
    `upstreamEdns`), whatever the client sent. Every server on 127.0.0.1 → the socket binds 127.0.0.1 too
    (see the macOS port gotcha below).
    With `kona.upstream.tls-name` set, every server is asked over TLS instead (no UDP, no TC retry), each
    through its `TlsConnection`: one connection kept open (closed after 30 s with nothing live), questions
    pipelined and matched by ID and question, one connect at a time and nothing remembered of a failed
    one (so a clock fixed by NTP heals by itself). A question that gives up (at the timeout: not when
    another server wins, since its answer is still timed) keeps its ID reserved ("abandoned") until its
    late answer arrives (dropped quietly, not rejected) or the connection closes. So a question queued on a
    connection still being set up when another server wins is sent once it's up, only to be timed, and that
    time includes the handshake (the minute's median absorbs it).
    A close mid-question re-asks it once, only if it went out on a connection that had already answered
    and still has time. One shared JDK `SslContext`, default trust, hostname verification, the name as SNI
    (`newHandler(alloc, name, port)`). Tests trust the fake servers through `javax.net.ssl.trustStore`
    (`upstream-truststore.p12`), never injected trust managers: `TlsForwardingEndToEndTest`,
    `TlsWrongNameEndToEndTest`, `TlsUntrustedEndToEndTest`.
  - `engine/dns/Message` reads upstream answers **in place**: validation, addresses, TTLs and summaries, and
    copies with a new ID, the client's spelling of the name, TTLs counted down, or truncated to header plus
    question. Upstream answers are relayed byte for byte, never re-encoded: Netty's decoder doesn't
    decompress names inside SOA and other records, so re-encoding would corrupt them.
  - `engine/hosts/EtcHosts`: an immutable parsed hosts file. Names are lower cased; an address's first name
    answers its PTR; a name whose addresses are all 0.0.0.0/:: is blocked; blocklist entries share one
    `Entry`. Bad lines and names are skipped and counted.
  - `engine/dns/cache/ResponseCache`: LRU (`util/LruMap`) of whole upstream answers keyed by name, type, class, DO and CD, not
    EDNS: kept without upstream's OPT record (`Message.withoutOpt`; one that can't come out cleanly isn't
    cached), and `UpstreamResolver.forClient` adds Kona's own (`Message.withOpt`, the client's DO bit) for a client
    that sent one, so one copy serves both. Upstream's OPT options (padding over TLS, cookies, extended
    errors) never reach clients. TTLs clamped to `min-ttl`/`max-ttl` when stored and counted down when served. Negative answers only with
    `kona.cache.negative` and an SOA, for its negative TTL; "no records" ones (NOERROR, none of the type: HTTPS,
    say) at least `kona.cache.no-records-min-ttl`, NXDOMAIN ones at least `kona.cache.not-found-min-ttl`; a "no records" one
    with no SOA (NextDNS's answer for a blocked name's HTTPS or AAAA) only with
    `kona.cache.no-records-without-soa-ttl`, standing in for the SOA's TTL (dnsmasq's `neg-ttl`), and only
    for AAAA and HTTPS questions (`NO_SOA_KEPT_TYPES`): never an empty A. Expired answers are kept `kona.cache.stale` longer (RFC 8767, and
    saved across restarts with a negative `remainingMillis`): `UpstreamResolver.upstreamFailed` serves one when
    upstream times out or answers with an error (SERVFAIL, REFUSED, ...), every TTL 30 s (`Outcome.STALE`, dropped again if it
    was a block), and for `FAILURE_RECHECK_MILLIS` after, at once (`staleAfterFailure`). With
    `kona.cache.serve-expired`, any expired answer still kept is served stale (`ResponseCache.expired`,
    `Outcome.STALE`, TTL 30 s) and asked of upstream again behind it, once (`UpstreamResolver.askAhead`, while under half of
    `max-pending` is in use; `Counters.expiredRefreshed`). An upstream answer that can't be cached (a
    "not found" without an SOA, one over 4 KB, ...) still replaces what was cached for its question
    (`ResponseCache.forget`): otherwise serve-expired would go on serving the old answer stale for all
    of `kona.cache.stale`. Only an answer does (`UpstreamMessages.isAnswer`: NOERROR or NXDOMAIN, no
    extended RCODE, not truncated); any error (SERVFAIL, REFUSED, FORMERR, NOTIMP, BADVERS, ...) or a
    truncated answer (over TLS, which isn't asked again over TCP), saying nothing of the name, goes to
    `upstreamFailed` when an expired answer is kept, and that's served stale. With
    `kona.cache.prefetch`, a hit in the last tenth of an answer's life sends one refresh with no client
    waiting (`takePrefetch`, `UpstreamResolver.prefetch`), only while under half of `max-pending` is in use; its
    `PendingUpstream` entry has no waiters, so clients asking once the answer expires join it. The Resolver's
    clock is `NettyLoop::now` but in the resolver tests (`AbstractResolverTest`, `setClock`); its parts
    (`LocalResolver`, `UpstreamResolver`, `QueryRecorder`) read it through the `Resolver`.
  - `engine/metrics/`: `QueryLog` (ring of the last `kona.query-log.size` queries with sequence numbers, for
    the live tail), `RateMeter` (queries per second by series for the live chart, and each minute of the
    last 24 hours by series with its median upstream round trip, for the day chart, and how many queries
    answered came from the cache or upstream, `answered`, and from the hosts file, for the cache chart),
    `UpstreamMeter` (each server's minutes: median response time, answered, failed), `MinuteMedians`
    (a minute's median from a 256-value reservoir, 24 hours of them, for both), `ClientHistory` (each
    allowed client's quarter hours of the last 24 hours by series, at most 512 clients, the quietest
    dropped), `Outcome`. Saved across restarts with `kona.state.dir` (below); `QueryLog.after` skips slots
    nothing has filled, as a restore into a larger `query-log.size` leaves.
- `components/views/` is the pages' one model: one record per file (`package-info.java` describes them),
  which `Views` builds (with `CachePage` and `DiagnosticsPage`), formatted by
  `Formats`, with the 24-hour charts as SVG points from `Charts`, and `controllers/api/v1/Dashboard` serves
  them: `/overview`, `/rate`, `/queries` (`?after=<seq>&limit=`), `/clients`, `/clients/{address}`
  (percent-encoded; 404 for a client not heard from), `/cache` (`?filter=&show=&limit=`: what the cache
  holds, newest first, filtered and classified as `Resolver.droppedAs` would serve it; copied on the loop by
  `ResponseCache.list`, which marks nothing used, then read off it), `POST /cache/refresh` (JSON
  `{"name", "type"}`, only as `application/json` (`JsonContentTypeFilter`) so no other site can send it from a browser: forgets every
  copy of the answer and asks upstream again now, `Resolver.refresh`; 404 if none was cached), `/hosts`, `/lookup?name=&type=` (what
  Kona would answer, asking no one), `/diagnostics`. `controllers/api/v1/Status` serves `/status` and `/config`
  (`components/config/ConfigSummary`, each setting with its source; the dnsmasq option each replaces is
  in its comment in `application.conf`, not on the page).
- An API route returns its record as is: the records under `entities/api/response/v1` and the page
  records in `components/views/` implement the marker `entities/api/response/ApiResponse`, which
  `mappers/response/api/KonaApiResponseMapper` renders as a 200 of UTF-8 JSON. `engine/`'s
  `RateMeter.Live` stays free of it: `StatusResponse.Rate` wraps it with `@JsonValue`, so the JSON is
  the meter's own. A failure is thrown, never returned: an `exceptions/api/KonaApiException`
  (`ApiBadRequestException`, `ApiNotFoundException`), which `KonaApiExceptionResponseMapper` renders as
  `{"error":"<message>"}` with its status. Both mappers extend curacao-jackson's,
  given `KonaJacksonObjectMapper`'s mapper: the record mapper is only a constructor on
  `AbstractJacksonReturnTypeMapper`, and the exception mapper is an `AbstractJacksonExceptionMapper`, which
  sends the exception's own status and headers with the body `toError` returns; if `toError` throws
  or returns null, Curacao logs an ERROR and sends the status and headers without a body. No route returns a `ResponseEntity`, so there is no
  mapper for one. A route never returns null: Curacao neither renders nor completes a null result, so the
  request hangs until the async timeout.
- **Front end**: `controllers/Index` renders `templates/index.ftl` for every GET
  outside `/api/` and `/static/`; the Vue 3 + vue-router app in `src/main/webapp/vue` (Vite 8) mounts on `#app`.
  `ViteManifest` reads `static/app/manifest.json` or points at the Vite dev server. Pages: `/` (overview:
  tiles, `LiveRate.vue`, the 24-hour `DayChart.vue`, `CacheChart.vue` (shares answered from the cache
  and the hosts file, `Charts.cacheDay`), `UpstreamChart.vue` (each server's median response time on one scale, dots where it
  failed, `Charts.upstreamsDay`), latest queries, top lists), `/queries` (live tail:
  polls `/queries?after=` every second, keeps 500 rows, pause, filter), `/clients` and `/clients/:address`
  (each client's `DayChart`, queries and top lists), `/cache` (every answer held, live every 3 s: kind, when
  added, when it expires; pause, filter; ↻ on a row refreshes it from upstream), `/hosts` (file stats and the lookup), `/config`,
  `/diagnostics`.
  `LiveRate.vue` draws three series every animation frame for a clock, 2 s behind, snapped to device
  pixels. The frontend-maven-plugin installs Node into `src/main/webapp/node`; `npm ci` needs
  `package-lock.json` committed.

## Gotchas

- DNS over TLS needs a correct clock to check certificates: if NTP resolves its servers' names through
  Kona, a long power-off (fake-hwclock's stale time) could leave TLS, and so DNS and NTP, failing.
- Everything arriving on port 53 is attacker controlled. `Message` checks every length and only follows
  compression pointers backwards. Datagrams that don't decode as a query (including responses, which would
  make Kona a reflector) are counted and dropped; the UDP listener is never closed over one. Queries from
  outside `kona.dns.allow` get no reply at all.
- Limits that keep a client (or a forged source) from turning Kona against others or its own memory,
  each with a test: UDP answers are never over `Message.MAX_UDP_PAYLOAD` (1232 bytes) whatever a
  client's EDNS claims, so bigger ones are truncated (no amplification, no fragments); a TCP
  connection whose answers go unread isn't read further (`TcpFrontend`'s writability), then idles
  out; at most `Resolver.MAX_WAITING` queries wait on one upstream question; answers over
  `ResponseCache.MAX_CACHED_LENGTH` (4 KB) aren't cached; a TCP query begun must arrive whole within
  `kona.dns.tcp.idle-timeout` of its first byte (`TcpMessageDeadline`: any byte resets the idle timeout,
  so a byte now and then would otherwise hold a connection for good); one client has at most
  `kona.dns.tcp.max-connections-per-client` of the `max-connections` (a `client-subnet-from` forwarder,
  which connects for every device behind it, isn't held to that); with `max-connections` open, a new
  connection closes another (`TcpConnectionTable.toClose`: the one longest without a query of the
  client with the most open, a forwarder's only once no one else's are left; counted on `/diagnostics`
  as "closed to make room"), so connections that never finish a query, reopened as fast as they're
  closed, can't keep everyone else out, and a flood of new ones closes its own, not a slower client's
  kept open between queries. Not closed on purpose: an attacker with one connection from each of 60
  or more addresses ties every client at one, and the one longest without a query goes, a slow
  client's too. Preferring connections that never sent a query was tried and dropped: a flood of
  one-query connections then closed new clients' connections before their first query.
  And one client has at most
  `kona.upstream.max-pending-per-client` questions waiting on upstream. `TcpSlowClientsEndToEndTest`,
  `TcpConnectionsEndToEndTest`, `TcpConnectionTableTest`, `UpstreamResolverTest`, `PendingUpstreamTest`. Clients are counted by exact address, IPv6
  too: every device on a LAN shares its /64, so counting by /64 would make the house one client.
- Under epoll the UDP listener receives up to 16 queries per `recvmmsg` (`EpollChannelOption
  .MAX_DATAGRAM_PAYLOAD_SIZE`, 4 KB slots: recvmmsg truncates what doesn't fit a slot), and a
  `FlushConsolidationHandler` holds answers until the read (or the loop's task) completes, so a burst of
  answers leaves in one `sendmmsg`. Socket buffers are 1 MB. Upstream sockets and TCP use epoll channels
  too. `StatusPagesEndToEndTest.usesEpollWhereItIsAvailable` checks it on Linux.
- Netty's datagram channels read into 2 KB by default: both UDP channels set a `FixedRecvByteBufAllocator`
  of 64 KB, or large answers are cut short (`ForwardingEndToEndTest.truncatesAnswersTooBigForTheClient`).
- `DatagramDnsResponseEncoder` matches any `AddressedEnvelope`, so a raw `DatagramPacket` written past it
  fails a cast: `UdpFrontend.ResponseEncoder` accepts only envelopes of a `DnsResponse`.
- Upstreams must be IP literals (Kona is the resolver), and `KonaDnsConfig` refuses an upstream that is Kona
  itself (same port on the bind address, loopback or a local interface when bound to the wildcard).
- Deliberate differences from dnsmasq 2.80, measured with dig: a name in the hosts file is answered
  for every type (AAAA/MX/HTTPS with no records) instead of forwarding the types it lacks, so blocked names
  never leave the house; plain names get NXDOMAIN (dnsmasq gave NOERROR) for every type; rebind protection
  covers IPv6 too, so NextDNS's `::` for blocked names is dropped like its `0.0.0.0`; and names in
  `kona.rules.reserved-domains` (local, lan, home.arpa, internal, resolver.arpa, ...: application.conf
  has the list and why) are never forwarded, as `local-domains` (which adds to them, not replaces them).
- Curacao reads its configuration once per JVM: a fresh JVM per test class (surefire `reuseForks=false`).
  Tests override list settings with numbered system properties (`kona.upstream.servers.0`), which Typesafe
  Config reads as a list; each end-to-end test gets its own copy of `etc-hosts-test.txt` so it can change it.
- Test sockets bind 127.0.0.1 (`TestDns.loopbackSocket`), never every address: Java's `new DatagramSocket()`
  is dual-stack IPv6, and macOS gives such a socket a port a socket of 127.0.0.1 already holds (Kona's, or a
  fake upstream's), whose answers then go to that socket instead. That was the "Receive timed out" flake.
- Tests read answers with Netty's *response* decoder, which Kona's code never uses, and `FakeUpstream`
  builds answers byte by byte with compressed names, so they don't test Kona against itself.
- curacao-jetty12-server requires a base resource: `src/main/webapp` from the source tree, or `webapp/` on
  the classpath in the fat JAR. Don't delete `src/main/webapp`. Never inline `<script>` in `index.ftl`.
- FreeMarker records need compatibility 2.3.35 and `Multi-Release: true` in the fat JAR (set).
- `kona.dns.client-subnet-from`: queries from a listed forwarder (a VPN server, say, that sends every
  device's DNS from its own address) are logged, and counted in `ClientHistory`, as from the whole
  address in their EDNS Client Subnet option (`engine/dns/ClientSubnet`, read in `Messages.request` into
  `Request.Edns`; `Resolver.clientOf`). Only those records change: answers go to the forwarder, the allow
  list is checked against it, and the option never goes upstream (Kona's upstream OPT is its own).
  `ClientSubnetEndToEndTest`.
- DNS rebinding: a page can point a name of its own at Kona's address and then read the API as its own
  site, but its requests still carry that name. Every controller extends `controllers/AbstractController`,
  whose `@Controller(filters = {AllowedHostFilter.class, ApiAuthenticationFilter.class})` Curacao runs on
  each of its subclasses' routes, before a route's own filters. `AllowedHostFilter` refuses a `Host` (port stripped, lower cased) not in `kona.api.allowed-hosts` with a
  403, as JSON through `mappers/response/api/KonaApiExceptionResponseMapper` (`{"error":"Invalid Host"}`,
  which on purpose says nothing of what's allowed or where that's set). A new controller extends
  `AbstractController`; a subclass can't drop its filters. Index is filtered too: it holds no data, but a
  host missing from the list then gets a 403, not a page whose every API call fails. A device that gets
  "Invalid Host" opened Kona at a name missing from `kona.api.allowed-hosts`.
  The JDK HttpClient can't set `Host`: `AllowedHostFilterTest` mocks it, and
  `StatusPagesEndToEndTest.refusesARequestAddressedToAnotherHostTest` sends raw HTTP over a socket.
- HTTP Basic: `AbstractController` lists `ApiAuthenticationFilter` after `AllowedHostFilter`, and
  `/cache/refresh`'s own `JsonContentTypeFilter` runs after both, so a foreign Host gets its 403 before any prompt and
  someone not logged in a 401 before any 415. The filter runs before Curacao maps a route's arguments,
  so nothing of a request is read for someone not logged in; anyone else gets a JSON 401, an `ApiUnauthorizedException` that carries
  `WWW-Authenticate: Basic realm="Kona", charset="UTF-8"` (what makes a browser prompt) for the
  exception mapper to send, so the filter writes nothing to the response, and the user
  let in is left under `ApiAuthenticationFilter.USER_PROPERTY`. `components/api/ApiAuthenticator` checks
  `kona.api.users` (bcrypt hashes from `tools/HashPassword.java`, via kolich-security's `PasswordHasher`;
  jbcrypt is declared because it's optional there) and remembers a login that matched as a keyed digest,
  since bcrypt is slow on purpose and the pages poll every second or so; an unknown name is checked
  against a user's hash all the same, so timing doesn't tell names apart. No users means every request
  gets a 401. `controllers/RoutesTest` checks that every controller extends `AbstractController` (update its
  count with a new controller); `LoginEndToEndTest` that the filters run on a route of each; test helpers log in through `AbstractEndToEndTest.loggedIn`.
- Log query names (peer-supplied) through `util/Logs.safe`, never raw. Kona logs no individual queries;
  the query log and pages show them.

## Code Style

Checkstyle and PMD (rules from kolich-build-config via kolich-parent) run in
`mvn package`, and compiler warnings are errors. Notably: `final` params/locals, member fields end in `_`,
non-exception classes are `final`, method/record parameters start on a new line, wrapped lines indent
exactly 8 more than the statement (never deeper: extract a local instead), fields before nested types,
`/* package */` on package-private members, Javadoc summary sentences end with a period, overloads next to
each other, method names of two characters or more, and the MIT license header is on every `.java` file.
Records: built with `new X(...)`; an `of(...)` only where it does work the constructor doesn't
(defaults, fewer arguments: `Answer.of`), and no `from<Source>(...)`: a record never knows the type it is
built from, the caller maps (`Status` maps the `DnsServer` for `/status`). Each record's compact
constructor checks every reference component that isn't `@Nullable` (`checkNotNull(x, "X cannot be
null.")`), the state file's `*Json` records too (Jackson builds them through it): there, a field
`StateFile.fromJson` reads as possibly missing (`orEmpty`, a null check) is `@Nullable`, the rest are
required, and a file missing one fails to read and starts afresh, as before. `CacheRefreshRequest`, which
only Jackson builds and `Dashboard` validates, has no checks, so its 400s stay the same. Mark a component
`@Nullable` when it can be null (its Javadoc says so) or the constructor throws at runtime.
Builders: every setter and the `build()` go on a line of their own, however short the chain; only what makes
the builder stays on the first line (`new Foobar.Builder(type)`, then `.setBody(body)`, then `.build()`). A
builder held in a local is finished with a plain `names.build()`.

Collections: Guava `Immutable*` wherever possible, `Lists.newArrayList()` / `Maps.newHashMap()` /
`Sets.newHashSet()` otherwise. Use `foobar`-style placeholder names in tests. The style these rules enforce, and the parts no rule can
check, are written down in `CODESTYLE.md` at the root of kolich-parent: read it before writing new code.
Since kolich-parent 1.4.0 the rules also require: fields assigned in a constructor rather than where they
are declared, public methods before private ones, a method that can return null annotated `@Nullable`,
Javadoc in prose without `@param` or `@return` tags, streams collected with Guava's immutable collectors
(never `Collectors.toList()` or `Stream.toList()`), test method names that end in `Test`, and files of at
most 500 lines.
