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

package kona.engine.state;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.google.common.collect.ImmutableList;
import kona.engine.dns.RecordTypes;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.metrics.UpstreamMeter;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * What Kona keeps across restarts, in one JSON file in {@code kona.state.dir}: the cache, the last
 * 24 hours (the charts), each client's history and the query log, as of {@link Snapshot#savedAt}.
 * Readable with cat, less or jq: times are ISO 8601, outcomes by name, and each cached answer its
 * name, type and flags, with the answer itself (DNS wire format, as upstream sent it) in base64.
 * Objects are indented; arrays (1,440 minutes of counts) stay on one line each.
 *
 * <p>Starts with a format name and a version: a file without them, of another version, or larger
 * than {@link #MAX_BYTES}, is refused, and Kona starts afresh.
 *
 * <p>Written to a temporary file (mode 0600: it holds what the house asked) and moved into place,
 * so a crash part way never leaves half a file to read; the directory is made, mode 0700, if
 * missing.
 */
public final class StateFile {

    public static final String FILE_NAME = "kona.state.json";

    /**
     * A file larger than this isn't one Kona wrote (10,000 answers and 10,000 queries come to a few
     * MB): refused rather than read into memory.
     */
    public static final long MAX_BYTES = 64L * 1024L * 1024L;

    private static final String TEMP_NAME = FILE_NAME + ".tmp";
    private static final String FORMAT = "kona-state";
    private static final int VERSION = 1;

    private static final JsonInclude.Value LEAVE_OUT_NULLS =
            JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.NON_NULL);
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .defaultPropertyInclusion(LEAVE_OUT_NULLS)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();
    private static final ObjectWriter WRITER = MAPPER.writer(new DefaultPrettyPrinter()
            .withObjectIndenter(new DefaultIndenter("  ", "\n"))
            .withArrayIndenter(DefaultPrettyPrinter.NopIndenter.instance));

    /**
     * Everything kept, as it was when saved.
     *
     * <p>{@code savedAt}: when, by the wall clock: what's restored is aged by the time since.
     * {@code cache}: the cache's answers, least recently used first. {@code day}: the last 24
     * hours, minute by minute. {@code upstreams}: each upstream server's last 24 hours, minute by
     * minute. {@code clients}: each client's history, the one heard from longest ago first.
     * {@code queries}: the query log, oldest first.
     */
    public record Snapshot(
            Instant savedAt,
            @Nullable List<ResponseCache.Saved> cache,
            @Nullable RateMeter.Day day,
            @Nullable List<UpstreamMeter.Day> upstreams,
            @Nullable List<ClientHistory.Snapshot> clients,
            @Nullable List<QueryLog.QueryEvent> queries) {

        public Snapshot {
            checkNotNull(savedAt, "Saved at cannot be null.");
        }

    }

    // The file's JSON, field by field. Fields added since version 1 are left out of an older file,
    // and read as empty; an older Kona leaves out the ones it doesn't know.

    private record FileJson(
            @Nullable String format,
            int version,
            String savedAt,
            @Nullable List<AnswerJson> cache,
            @Nullable DayJson day,
            @Nullable List<UpstreamJson> upstreams,
            @Nullable List<ClientJson> clients,
            @Nullable List<QueryJson> queries) {

        private FileJson {
            checkNotNull(savedAt, "Saved at cannot be null.");
        }

    }

    // An answer saved under "edns" (before one copy served both) is read as one key; an older Kona
    // reads this one's missing "edns" as false, and its message has no OPT record, as it expects.
    private record AnswerJson(
            String name,
            int type,
            String typeName,
            int dnsClass,
            boolean dnssecOk,
            boolean checkingDisabled,
            long ageMillis,
            long remainingMillis,
            String message) {

        private AnswerJson {
            checkNotNull(name, "Name cannot be null.");
            checkNotNull(typeName, "Type name cannot be null.");
            checkNotNull(message, "Message cannot be null.");
        }

    }

    private record DayJson(
            @Nullable List<Long> here,
            @Nullable List<Long> upstream,
            @Nullable List<Long> blocked,
            @Nullable List<Long> upstreamMicros,
            @Nullable List<Long> fromCache,
            @Nullable List<Long> fromUpstream,
            @Nullable List<Long> fromHosts) {

    }

    private record UpstreamJson(
            @Nullable String server,
            @Nullable List<Long> micros,
            @Nullable List<Long> answered,
            @Nullable List<Long> failed) {

    }

    private record ClientJson(
            String client,
            String firstSeen,
            String lastSeen,
            long here,
            long upstream,
            long blocked,
            @Nullable List<Long> hereQuarters,
            @Nullable List<Long> upstreamQuarters,
            @Nullable List<Long> blockedQuarters) {

        private ClientJson {
            checkNotNull(client, "Client cannot be null.");
            checkNotNull(firstSeen, "First seen cannot be null.");
            checkNotNull(lastSeen, "Last seen cannot be null.");
        }

    }

    private record QueryJson(
            long seq,
            String time,
            String client,
            String transport,
            @Nullable String name,
            String type,
            String outcome,
            @Nullable String rcode,
            @Nullable List<String> answers,
            @Nullable String upstream,
            long micros,
            @Nullable String detail) {

        private QueryJson {
            checkNotNull(time, "Time cannot be null.");
            checkNotNull(client, "Client cannot be null.");
            checkNotNull(transport, "Transport cannot be null.");
            checkNotNull(type, "Type cannot be null.");
            checkNotNull(outcome, "Outcome cannot be null.");
        }

    }

    private StateFile() {
    }

    public static void write(
            final Path dir,
            final Snapshot snapshot) throws IOException {
        final boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        if (!Files.isDirectory(dir)) {
            if (posix) {
                Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rwx------")));
            } else {
                Files.createDirectories(dir);
            }
        }

        final Path temp = dir.resolve(TEMP_NAME);
        Files.deleteIfExists(temp);
        if (posix) {
            Files.createFile(temp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(temp);
        }

        Files.write(temp, WRITER.writeValueAsBytes(toJson(snapshot)), StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING);
        Files.move(temp, dir.resolve(FILE_NAME), StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * What was saved in {@code dir}, or empty if nothing was.
     *
     * @throws IOException if there is a file, but not one this Kona can read
     */
    public static Optional<Snapshot> read(
            final Path dir) throws IOException {
        final Path file = dir.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }

        final long size = Files.size(file);
        if (size > MAX_BYTES) {
            throw new IOException("A state file of " + size + " bytes");
        }

        final FileJson json = MAPPER.readValue(file.toFile(), FileJson.class);
        if (!FORMAT.equals(json.format())) {
            throw new IOException("Not a Kona state file");
        }

        if (json.version() != VERSION) {
            throw new IOException("A state file of version " + json.version() + ", not " + VERSION);
        }

        try {
            return Optional.of(fromJson(json));
        } catch (final DateTimeParseException | IllegalArgumentException | NullPointerException e) {
            throw new IOException("A state file Kona can't read: " + e.getMessage(), e);
        }
    }

    private static FileJson toJson(
            final Snapshot snapshot) {
        final RateMeter.Day day = snapshot.day();
        return new FileJson(FORMAT, VERSION, snapshot.savedAt().toString(),
                snapshot.cache().stream().map(StateFile::answerJson).collect(ImmutableList.toImmutableList()),
                new DayJson(day.here(), day.upstream(), day.blocked(), day.upstreamMicros(), day.fromCache(),
                        day.fromUpstream(), day.fromHosts()),
                snapshot.upstreams().stream()
                        .map(u -> new UpstreamJson(u.server(), u.micros(), u.answered(), u.failed()))
                        .collect(ImmutableList.toImmutableList()),
                snapshot.clients().stream().map(StateFile::clientJson).collect(ImmutableList.toImmutableList()),
                snapshot.queries().stream().map(StateFile::queryJson).collect(ImmutableList.toImmutableList()));
    }

    private static AnswerJson answerJson(
            final ResponseCache.Saved saved) {
        final ResponseCache.Key key = saved.key();
        return new AnswerJson(key.name(), key.type(), RecordTypes.name(key.type()), key.dnsClass(),
                key.dnssecOk(), key.checkingDisabled(), saved.ageMillis(), saved.remainingMillis(),
                Base64.getEncoder().encodeToString(saved.message()));
    }

    private static ClientJson clientJson(
            final ClientHistory.Snapshot client) {
        return new ClientJson(client.client(), client.firstSeen().toString(), client.lastSeen().toString(),
                client.here(), client.upstream(), client.blocked(), client.hereQuarters(), client.upstreamQuarters(),
                client.blockedQuarters());
    }

    private static QueryJson queryJson(
            final QueryLog.QueryEvent query) {
        final Outcome outcome = query.outcome();
        return new QueryJson(query.seq(), query.time().toString(), query.client(), query.transport(), query.name(),
                query.type(), outcome.name(), query.rcode(), query.answers(), query.upstream(),
                query.micros(), query.detail());
    }

    private static Snapshot fromJson(
            final FileJson json) {
        final DayJson day = json.day() != null ? json.day()
                : new DayJson(null, null, null, null, null, null, null);
        final RateMeter.Day restoredDay = new RateMeter.Day(RateMeter.MINUTE_MILLIS, orEmpty(day.here()),
                orEmpty(day.upstream()), orEmpty(day.blocked()), orEmpty(day.upstreamMicros()),
                orEmpty(day.fromCache()), orEmpty(day.fromUpstream()), orEmpty(day.fromHosts()));

        return new Snapshot(Instant.parse(json.savedAt()),
                orEmpty(json.cache()).stream().map(StateFile::saved).collect(ImmutableList.toImmutableList()),
                restoredDay,
                orEmpty(json.upstreams()).stream()
                        .filter(u -> u.server() != null)
                        .map(u -> new UpstreamMeter.Day(u.server(), orEmpty(u.micros()), orEmpty(u.answered()),
                                orEmpty(u.failed())))
                        .collect(ImmutableList.toImmutableList()),
                orEmpty(json.clients()).stream().map(StateFile::client).collect(ImmutableList.toImmutableList()),
                orEmpty(json.queries()).stream().map(StateFile::query).collect(ImmutableList.toImmutableList()));
    }

    private static ResponseCache.Saved saved(
            final AnswerJson answer) {
        final ResponseCache.Key key = new ResponseCache.Key(answer.name(), answer.type(), answer.dnsClass(),
                answer.dnssecOk(), answer.checkingDisabled());
        return new ResponseCache.Saved(key, Base64.getDecoder().decode(answer.message()), answer.ageMillis(),
                answer.remainingMillis());
    }

    private static ClientHistory.Snapshot client(
            final ClientJson client) {
        return new ClientHistory.Snapshot(client.client(), Instant.parse(client.firstSeen()),
                Instant.parse(client.lastSeen()), client.here(), client.upstream(), client.blocked(),
                orEmpty(client.hereQuarters()), orEmpty(client.upstreamQuarters()), orEmpty(client.blockedQuarters()));
    }

    private static QueryLog.QueryEvent query(
            final QueryJson query) {
        return new QueryLog.QueryEvent(query.seq(), Instant.parse(query.time()), query.client(), query.transport(),
                query.name(), query.type(), Outcome.valueOf(query.outcome()), query.rcode(),
                ImmutableList.copyOf(orEmpty(query.answers())), query.upstream(), query.micros(), query.detail());
    }

    private static <T> List<T> orEmpty(
            final List<T> values) {
        return values == null ? ImmutableList.of() : values;
    }

}
