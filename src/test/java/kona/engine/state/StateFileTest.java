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

package kona.engine.state;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.ImmutableList;
import kona.engine.dns.cache.ResponseCache;
import kona.engine.metrics.ClientHistory;
import kona.engine.metrics.Outcome;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.metrics.UpstreamMeter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class StateFileTest {

    private static final Instant SAVED = Instant.parse("2026-11-29T23:00:00Z");

    @Test
    public void readsBackWhatItWroteTest(
            @TempDir final Path dir) throws Exception {
        final StateFile.Snapshot written = snapshot();
        final Path state = dir.resolve("kona");
        StateFile.write(state, written);
        final StateFile.Snapshot read = StateFile.read(state).orElseThrow();

        assertEquals(SAVED, read.savedAt());
        final ResponseCache.Saved answer = read.cache().get(0);
        assertEquals(written.cache().get(0).key(), answer.key());
        assertArrayEquals(new byte[] {1, 2, 3}, answer.message());
        assertEquals(5_000L, answer.ageMillis());
        assertEquals(295_000L, answer.remainingMillis());
        assertEquals(written.day(), read.day());
        assertEquals(written.upstreams(), read.upstreams());
        assertEquals("192.0.2.53:853", read.upstreams().get(0).server());
        assertEquals(written.clients(), read.clients());
        assertEquals(written.queries(), read.queries());
        assertNull(read.queries().get(1).rcode());
        assertNull(read.queries().get(0).detail());
    }

    @Test
    public void readsAFileSavedBeforeUpstreamsAndTheCacheAndHostsSharesWereKeptTest(
            @TempDir final Path dir) throws Exception {
        StateFile.write(dir, snapshot());
        final Path file = dir.resolve(StateFile.FILE_NAME);
        // As an older Kona wrote it: no upstreams, no cache or hosts file share, and answers under "edns" too.
        final ObjectMapper mapper = new ObjectMapper();
        final ObjectNode json = (ObjectNode) mapper.readTree(file.toFile());
        json.remove("upstreams");
        ((ObjectNode) json.get("day")).remove(ImmutableList.of("fromCache", "fromUpstream", "fromHosts"));
        ((ObjectNode) ((ArrayNode) json.get("cache")).get(0)).put("edns", true);

        Files.writeString(file, mapper.writeValueAsString(json));

        final StateFile.Snapshot read = StateFile.read(dir).orElseThrow();
        assertEquals(ImmutableList.of(), read.upstreams());
        assertEquals(ImmutableList.of(), read.day().fromCache());
        assertEquals(ImmutableList.of(), read.day().fromHosts());
        assertEquals(RateMeter.DAY_MINUTES, read.day().here().size(), "the rest of the day still read");
        assertEquals(new ResponseCache.Key("foobar.example.com", 1, 1, false, false), read.cache().get(0).key());
    }

    @Test
    public void keepsWhatTheHouseAskedToItselfTest(
            @TempDir final Path dir) throws Exception {
        final Path state = dir.resolve("kona");
        StateFile.write(state, snapshot());
        if (Files.getFileStore(dir).supportsFileAttributeView("posix")) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(state)));
            assertEquals("rw-------", PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(state.resolve(StateFile.FILE_NAME))));
        }

        // Saved again over the last one, with no temporary file left behind.
        StateFile.write(state, snapshot());
        try (var files = Files.list(state)) {
            assertEquals(1L, files.count());
        }
    }

    @Test
    public void findsNothingWhereNothingWasSavedTest(
            @TempDir final Path dir) throws Exception {
        assertFalse(StateFile.read(dir).isPresent());
        assertFalse(StateFile.read(dir.resolve("missing")).isPresent());
    }

    @Test
    public void refusesAFileItDidntWriteOrOfAnotherVersionTest(
            @TempDir final Path dir) throws Exception {
        final Path file = dir.resolve(StateFile.FILE_NAME);
        Files.writeString(file, "foobar");
        assertThrows(IOException.class, () -> StateFile.read(dir));
        Files.writeString(file, "{\"format\": \"foobar\", \"version\": 1}");
        assertThrows(IOException.class, () -> StateFile.read(dir));

        StateFile.write(dir, snapshot());
        Files.writeString(file, Files.readString(file).replace("\"version\" : 1", "\"version\" : 99"));
        final IOException e = assertThrows(IOException.class, () -> StateFile.read(dir));
        assertTrue(e.getMessage().contains("version 99"), e.getMessage());

        // Cut short: refused, not half read.
        StateFile.write(dir, snapshot());
        final String whole = Files.readString(file);
        Files.writeString(file, whole.substring(0, whole.length() / 2));
        assertThrows(IOException.class, () -> StateFile.read(dir));
    }

    @Test
    public void writesJsonToReadWithCatOrJqTest(
            @TempDir final Path dir) throws Exception {
        StateFile.write(dir, snapshot());
        final String json = Files.readString(dir.resolve(StateFile.FILE_NAME));
        assertTrue(json.startsWith("{\n  \"format\" : \"kona-state\",\n  \"version\" : 1,"), json.substring(0, 60));
        assertTrue(json.contains("\"savedAt\" : \"2026-11-29T23:00:00Z\""));
        assertTrue(json.contains("\"name\" : \"foobar.example.com\""));
        assertTrue(json.contains("\"typeName\" : \"A\""));
        assertTrue(json.contains("\"outcome\" : \"BLOCKED\""));
        assertFalse(json.contains("\"rcode\" : null"), "nulls left out");
    }

    private static StateFile.Snapshot snapshot() {
        final RateMeter meter = new RateMeter(0L);
        meter.add(1_000L, Outcome.FORWARDED);
        meter.upstreamLatency(1_000L, 30_000L);
        meter.answered(1_000L, true);
        meter.answered(1_000L, false);
        meter.add(1_000L, Outcome.HOSTS);
        final UpstreamMeter upstreams = new UpstreamMeter(ImmutableList.of(new InetSocketAddress("192.0.2.53", 853)),
                0L);
        upstreams.answered(0, 1_000L, 21_000L);
        upstreams.failed(0, 1_000L);
        final ClientHistory clients = new ClientHistory();

        clients.add(1_000L, SAVED, "192.168.77.11", Outcome.BLOCKED);
        final QueryLog log = new QueryLog(10);
        log.add(new QueryLog.Query(SAVED, "192.168.77.11", "UDP", "foobar.example.com", "A", Outcome.FORWARDED,
                "NOERROR", ImmutableList.of("192.0.2.1", "CNAME foobar.example.net"), "192.0.2.53", 31_000L, null));
        log.add(new QueryLog.Query(SAVED, "192.168.77.11", "TCP", "ads.example.com", "AAAA", Outcome.BLOCKED, null,
                ImmutableList.of(), null, 200L, "in the hosts file as 0.0.0.0"));
        final ResponseCache.Saved answer = new ResponseCache.Saved(
                new ResponseCache.Key("foobar.example.com", 1, 1, false, false), new byte[] {1, 2, 3}, 5_000L,
                295_000L);

        return new StateFile.Snapshot(SAVED, ImmutableList.of(answer), meter.day(1_000L), upstreams.day(1_000L),
                clients.snapshots(1_000L), log.all());
    }

}
